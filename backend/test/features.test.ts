import { afterEach, describe, expect, it } from 'vitest';
import { addOpenPoolNumber, makeTestApp, register, sendPayload, type TestApp } from './helpers.js';

let t: TestApp;
afterEach(async () => {
  t?.services.pool?.stop();
  t?.services.userLinks?.stop();
  await t?.app.close();
});

const CLOUD = { WA_CLOUD_ENABLED: 'true', WA_CLOUD_TOKEN: 'x', WA_CLOUD_PHONE_NUMBER_ID: '1' };
const me = async (d: { auth: Record<string, string> }) => (await t.app.inject({ method: 'GET', url: '/v1/me', headers: d.auth })).json();
const linkOwn = (d: { auth: Record<string, string> }) =>
  t.app.inject({ method: 'POST', url: '/v1/whatsapp/link', headers: d.auth, payload: { phoneNumber: '+447700900321' } });

describe('remote feature switches', () => {
  it('reports every feature on by default, for any tier', async () => {
    t = await makeTestApp({ env: CLOUD });
    const d = await register(t);
    expect((await me(d)).features).toEqual({ waPool: true, waOwnLink: true, waCloud: true, telegram: true, familyV2: true });
  });

  it('GET /v1/features answers without a device token', async () => {
    t = await makeTestApp({ env: { FEATURE_WA_POOL: 'false' } });
    const r = await t.app.inject({ method: 'GET', url: '/v1/features' });
    expect(r.statusCode).toBe(200);
    expect(r.json()).toEqual({ features: { waPool: false, waOwnLink: true, waCloud: false, telegram: true, familyV2: true }, promo: null });
  });

  it('reports off when the server does not run the feature at all', async () => {
    t = await makeTestApp({ env: { WA_POOL_ENABLED: 'false', WA_USER_LINK_ENABLED: 'false', TELEGRAM_MODE: 'off' } });
    const d = await register(t);
    expect((await me(d)).features).toEqual({ waPool: false, waOwnLink: false, waCloud: false, telegram: false, familyV2: true });
  });

  it('FEATURE_WA_POOL=false hides the pool and never routes to it; Telegram is unaffected', async () => {
    t = await makeTestApp({ env: { FEATURE_WA_POOL: 'false' } });
    const d = await register(t);
    t.services.entitlements.grant(d.deviceId, 'basic', 30);
    const { sock } = await addOpenPoolNumber(t, '+447700900001');

    const m = await me(d);
    expect(m.features).toMatchObject({ waPool: false, waOwnLink: true, telegram: true });
    expect(m.channels.whatsapp).toMatchObject({ available: false, routes: [] });

    const r = await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: sendPayload() });
    expect(r.statusCode).toBe(200);
    expect(r.json().results[0]).toEqual({ channel: 'whatsapp', status: 'failed', error: 'no_route' });
    expect(sock.sent).toHaveLength(0);

    const code = (await t.app.inject({ method: 'POST', url: '/v1/telegram/link', headers: d.auth })).json().code;
    t.services.telegram.redeem('42', 'private', code);
    const tg = await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: sendPayload({ channels: ['telegram'], to: undefined }) });
    expect(tg.json().results[0]).toMatchObject({ channel: 'telegram', status: 'sent' });
  });

  it('FEATURE_WA_POOL=false leaves the Pro Cloud API route working', async () => {
    t = await makeTestApp({ env: { ...CLOUD, FEATURE_WA_POOL: 'false', FEATURE_WA_OWN_LINK: 'false' } });
    const d = await register(t);
    t.services.entitlements.grant(d.deviceId, 'pro', 30);
    await addOpenPoolNumber(t, '+447700900001');
    expect((await me(d)).channels.whatsapp.routes).toEqual(['cloud_api']);
    t.fetchImpl.mockImplementation(async () => ({ ok: false, status: 503, json: async () => ({}) }));
    const r = await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: sendPayload() });
    // Cloud API down: no fallback to the disabled pool.
    expect(r.json().results[0]).toMatchObject({ channel: 'whatsapp', status: 'failed' });
    expect(r.json().results[0].route).toBeUndefined();
    expect(t.wa.last().sent).toHaveLength(0);
  });

  it('FEATURE_WA_OWN_LINK=false: POST link is 403 feature_disabled, GET and DELETE still work', async () => {
    t = await makeTestApp({ env: { ...CLOUD, FEATURE_WA_OWN_LINK: 'false' } });
    const d = await register(t);
    t.services.entitlements.grant(d.deviceId, 'pro', 30);
    await addOpenPoolNumber(t, '+447700900001');

    const r = await linkOwn(d);
    expect(r.statusCode).toBe(403);
    expect(r.json().error).toMatchObject({ code: 'feature_disabled', feature: 'waOwnLink' });
    // Checked before the tier, so a free device gets the same answer.
    const free = await register(t);
    expect((await linkOwn(free)).json().error.code).toBe('feature_disabled');

    expect((await t.app.inject({ method: 'GET', url: '/v1/whatsapp/link', headers: d.auth })).statusCode).toBe(200);
    expect((await t.app.inject({ method: 'DELETE', url: '/v1/whatsapp/link', headers: d.auth })).statusCode).toBe(204);

    const m = await me(d);
    expect(m.features).toEqual({ waPool: true, waOwnLink: false, waCloud: true, telegram: true, familyV2: true });
    expect(m.channels.whatsapp.routes).toEqual(['cloud_api', 'pool']);
  });

  it('switching own-link off stops routing through an already linked number', async () => {
    t = await makeTestApp();
    const d = await register(t);
    t.services.entitlements.grant(d.deviceId, 'pro', 30);
    const { sock: poolSock } = await addOpenPoolNumber(t, '+447700900001');
    expect((await linkOwn(d)).statusCode).toBe(200);
    const own = t.wa.last();
    own.open();
    expect((await me(d)).channels.whatsapp.routes).toEqual(['own', 'pool']);

    (t.cfg as { FEATURE_WA_OWN_LINK: boolean }).FEATURE_WA_OWN_LINK = false;
    const m = await me(d);
    expect(m.features.waOwnLink).toBe(false);
    expect(m.channels.whatsapp.routes).toEqual(['pool']);
    expect(m.channels.whatsapp.ownNumber).toMatchObject({ status: 'open' });

    const r = await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: sendPayload() });
    expect(r.json().results[0]).toMatchObject({ status: 'sent', route: 'pool' });
    expect(own.sent).toHaveLength(0);
    expect(poolSock.sent.length).toBeGreaterThan(0);
  });
});
