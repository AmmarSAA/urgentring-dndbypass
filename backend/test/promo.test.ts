import { afterEach, describe, expect, it } from 'vitest';
import pino from 'pino';
import { loadConfig, parsePromoUntil, testConfig } from '../src/config.js';
import { HttpNtfyPublisher } from '../src/services/family/relay.js';
import { activeSub, addOpenPoolNumber, makeTestApp, register, sendPayload, type TestApp } from './helpers.js';

let t: TestApp;
afterEach(async () => {
  t?.services.pool?.stop();
  t?.services.userLinks?.stop();
  await t?.app.close();
});

const me = async (d: { auth: Record<string, string> }) => (await t.app.inject({ method: 'GET', url: '/v1/me', headers: d.auth })).json();
const entitlementRows = () => (t.db.prepare('SELECT COUNT(*) AS n FROM entitlements').get() as { n: number }).n;

describe('launch promo (FREE_PROMO_TIER / FREE_PROMO_UNTIL)', () => {
  it('is off by default: free stays free and promo is null', async () => {
    t = await makeTestApp();
    const d = await register(t);
    const m = await me(d);
    expect(m).toMatchObject({ tier: 'free', tierSource: 'none', promo: null });
    expect(m.channels.whatsapp.available).toBe(false);
    expect((await t.app.inject({ method: 'GET', url: '/v1/features' })).json().promo).toBeNull();
    const r = await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: sendPayload() });
    expect(r.statusCode).toBe(403);
    expect(r.json().error.code).toBe('tier_required');
  });

  it('basic promo lifts every device to basic without writing entitlements', async () => {
    t = await makeTestApp({ env: { FREE_PROMO_TIER: 'basic' } });
    const d = await register(t);
    await addOpenPoolNumber(t, '+447700900001');
    const m = await me(d);
    expect(m).toMatchObject({ tier: 'basic', tierSource: 'promo', promo: { tier: 'basic', until: null }, productId: null, tierExpiresAt: null });
    expect(m.channels.whatsapp).toMatchObject({ available: true, routes: ['pool'] });
    expect(m.channels.telegram.available).toBe(true);
    expect((await t.app.inject({ method: 'GET', url: '/v1/features' })).json().promo).toEqual({ tier: 'basic', until: null });
    expect(entitlementRows()).toBe(0);
  });

  it('/v1/send with a basic promo goes out through the WhatsApp pool', async () => {
    t = await makeTestApp({ env: { FREE_PROMO_TIER: 'basic' } });
    const d = await register(t);
    const { sock } = await addOpenPoolNumber(t, '+447700900001');
    const r = await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: sendPayload() });
    expect(r.statusCode).toBe(200);
    expect(r.json().results[0]).toMatchObject({ channel: 'whatsapp', status: 'sent', route: 'pool' });
    expect(sock.sent.length).toBeGreaterThan(0);
    expect(entitlementRows()).toBe(0);
  });

  it('abuse limits still apply to promo devices', async () => {
    t = await makeTestApp({ env: { FREE_PROMO_TIER: 'basic', RECIPIENT_LIMIT_PER_HOUR: '1' } });
    const d = await register(t);
    await addOpenPoolNumber(t, '+447700900001');
    const first = await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: sendPayload() });
    expect(first.json().results[0].status).toBe('sent');
    const second = await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: sendPayload() });
    const res = second.statusCode === 200 ? second.json().results[0] : second.json().error;
    expect(JSON.stringify(res)).toMatch(/limit/);
  });

  it('Pro-only features stay denied under a basic promo', async () => {
    t = await makeTestApp({ env: { FREE_PROMO_TIER: 'basic', WA_CLOUD_ENABLED: 'true', WA_CLOUD_TOKEN: 'x', WA_CLOUD_PHONE_NUMBER_ID: '1' } });
    const d = await register(t);
    await addOpenPoolNumber(t, '+447700900001');
    const link = await t.app.inject({ method: 'POST', url: '/v1/whatsapp/link', headers: d.auth, payload: { phoneNumber: '+447700900321' } });
    expect(link.statusCode).toBe(403);
    expect(link.json().error).toMatchObject({ code: 'tier_required', requiredTier: 'pro' });
    // No Pro routes (own number, Cloud API) for a promo-basic device.
    expect((await me(d)).channels.whatsapp.routes).toEqual(['pool']);
  });

  it('pro promo unlocks Pro', async () => {
    t = await makeTestApp({ env: { FREE_PROMO_TIER: 'pro' } });
    const d = await register(t);
    expect((await me(d)).tier).toBe('pro');
    const link = await t.app.inject({ method: 'POST', url: '/v1/whatsapp/link', headers: d.auth, payload: { phoneNumber: '+447700900321' } });
    expect(link.statusCode).toBe(200);
  });

  it('a higher real entitlement wins over the promo', async () => {
    t = await makeTestApp({ env: { FREE_PROMO_TIER: 'basic' } });
    const d = await register(t);
    t.services.entitlements.grant(d.deviceId, 'pro', 30);
    const m = await me(d);
    expect(m).toMatchObject({ tier: 'pro', tierSource: 'subscription', promo: { tier: 'basic' } });
    // An equal real tier is reported as the subscription too.
    const b = await register(t);
    t.services.entitlements.grant(b.deviceId, 'basic', 30);
    expect(await me(b)).toMatchObject({ tier: 'basic', tierSource: 'subscription' });
  });

  it('a real Play purchase verifies normally during a promo and keeps its details', async () => {
    t = await makeTestApp({ env: { FREE_PROMO_TIER: 'basic' } });
    const d = await register(t);
    t.play.subs['tok-pro-123456'] = activeSub(t.cfg.PLAY_PRODUCT_PRO, {
      externalAccountIdentifiers: { obfuscatedExternalAccountId: d.deviceId },
    });
    const r = await t.app.inject({
      method: 'POST',
      url: '/v1/billing/verify',
      headers: d.auth,
      payload: { productId: t.cfg.PLAY_PRODUCT_PRO, purchaseToken: 'tok-pro-123456' },
    });
    expect(r.statusCode).toBe(200);
    expect(r.json()).toMatchObject({ tier: 'pro', tierSource: 'subscription' });
    expect(await me(d)).toMatchObject({ tier: 'pro', productId: t.cfg.PLAY_PRODUCT_PRO });
  });

  it('an inactive purchase is still rejected during a promo', async () => {
    t = await makeTestApp({ env: { FREE_PROMO_TIER: 'basic' } });
    const d = await register(t);
    t.play.subs['tok-expired-1234'] = activeSub(t.cfg.PLAY_PRODUCT_BASIC, {
      subscriptionState: 'SUBSCRIPTION_STATE_EXPIRED',
      externalAccountIdentifiers: { obfuscatedExternalAccountId: d.deviceId },
    });
    const r = await t.app.inject({
      method: 'POST',
      url: '/v1/billing/verify',
      headers: d.auth,
      payload: { productId: t.cfg.PLAY_PRODUCT_BASIC, purchaseToken: 'tok-expired-1234' },
    });
    expect(r.statusCode).toBe(422);
    expect(r.json().error.code).toBe('purchase_invalid');
    // The device keeps its promo tier.
    expect(await me(d)).toMatchObject({ tier: 'basic', tierSource: 'promo' });
  });

  it('ends at FREE_PROMO_UNTIL', async () => {
    let clock = Date.parse('2027-01-31T12:00:00Z');
    t = await makeTestApp({ env: { FREE_PROMO_TIER: 'basic', FREE_PROMO_UNTIL: '2027-01-31' }, deps: { now: () => clock } });
    const d = await register(t);
    expect(await me(d)).toMatchObject({ tier: 'basic', tierSource: 'promo', promo: { tier: 'basic', until: '2027-02-01T00:00:00.000Z' } });

    clock = Date.parse('2027-02-01T00:00:00Z');
    expect(await me(d)).toMatchObject({ tier: 'free', tierSource: 'none', promo: null });
    expect((await t.app.inject({ method: 'GET', url: '/v1/features' })).json().promo).toBeNull();
    const r = await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: sendPayload({ fixTime: clock }) });
    expect(r.statusCode).toBe(403);
  });

  it('a date-time FREE_PROMO_UNTIL in the past means no promo', async () => {
    t = await makeTestApp({ env: { FREE_PROMO_TIER: 'basic', FREE_PROMO_UNTIL: '2020-01-01T00:00:00Z' } });
    const d = await register(t);
    expect(await me(d)).toMatchObject({ tier: 'free', promo: null });
  });
});

describe('promo config', () => {
  it('defaults to none', () => {
    expect(testConfig().FREE_PROMO_TIER).toBe('none');
    expect(testConfig().FREE_PROMO_UNTIL).toBeUndefined();
  });

  it('rejects unknown tiers and bad dates', () => {
    expect(() => testConfig({ FREE_PROMO_TIER: 'gold' })).toThrow(/FREE_PROMO_TIER/);
    expect(() => testConfig({ FREE_PROMO_TIER: 'basic', FREE_PROMO_UNTIL: 'next month' })).toThrow(/FREE_PROMO_UNTIL/);
    expect(() => testConfig({ FREE_PROMO_UNTIL: '31/01/2027' })).toThrow(/FREE_PROMO_UNTIL/);
  });

  it('parses dates and date-times', () => {
    expect(parsePromoUntil('2027-01-31')).toBe(Date.parse('2027-02-01T00:00:00Z'));
    expect(parsePromoUntil('2027-01-31T10:00:00+05:00')).toBe(Date.parse('2027-01-31T05:00:00Z'));
    expect(parsePromoUntil('soon')).toBeNull();
  });

  it('refuses a non-loopback ADMIN_HOST in production', () => {
    const key = Buffer.alloc(32, 1).toString('base64');
    expect(() => loadConfig({ ENCRYPTION_KEY: key, NODE_ENV: 'production', ADMIN_HOST: '0.0.0.0' })).toThrow(/ADMIN_HOST/);
    expect(loadConfig({ ENCRYPTION_KEY: key, NODE_ENV: 'production' }).ADMIN_HOST).toBe('127.0.0.1');
  });

  it('FAMILY_NTFY_PUBLISH_URL redirects publishes for the configured server only', async () => {
    const cfg = testConfig({ FAMILY_NTFY_SERVER: 'https://ur-ntfy.example.com/', FAMILY_NTFY_PUBLISH_URL: 'http://ntfy:80/', FAMILY_NTFY_TOKEN: 'tk' });
    const urls: string[] = [];
    const auths: (string | undefined)[] = [];
    const pub = new HttpNtfyPublisher(cfg, async (url, init) => {
      urls.push(url);
      auths.push(init.headers.Authorization);
      return { ok: true, status: 200 };
    }, pino({ level: 'silent' }));
    expect(await pub.publish('https://ur-ntfy.example.com', 'fam_a', 'x')).toBe(true);
    expect(await pub.publish('https://ntfy.sh', 'fam_b', 'x')).toBe(true);
    expect(urls).toEqual(['http://ntfy:80/fam_a', 'https://ntfy.sh/fam_b']);
    expect(auths[0]).toBe('Bearer tk');
    // Inboxes still on an older server (ntfy.sh) never receive our token.
    expect(auths[1]).toBeUndefined();
    expect(() => testConfig({ FAMILY_NTFY_PUBLISH_URL: 'ntfy:80' })).toThrow(/FAMILY_NTFY_PUBLISH_URL/);
  });

  it('still refuses OTP_DEV_LOG in production', () => {
    expect(() => loadConfig({ ENCRYPTION_KEY: Buffer.alloc(32, 1).toString('base64'), NODE_ENV: 'production', OTP_DEV_LOG: 'true' })).toThrow(/OTP_DEV_LOG/);
    // NODE_ENV defaults to production, so an unset NODE_ENV is refused too.
    expect(() => loadConfig({ ENCRYPTION_KEY: Buffer.alloc(32, 1).toString('base64'), OTP_DEV_LOG: 'true' })).toThrow(/OTP_DEV_LOG/);
  });
});
