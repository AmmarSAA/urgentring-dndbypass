import { createHmac } from 'node:crypto';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { activeSub, makeTestApp, register, type TestApp } from './helpers.js';

let t: TestApp;
afterEach(async () => {
  t?.services.pool?.stop();
  await t?.app.close();
});

describe('WhatsApp Cloud API webhook', () => {
  const env = { WA_CLOUD_APP_SECRET: 'app-secret', WA_CLOUD_VERIFY_TOKEN: 'verify-me' };

  it('GET verification echoes challenge only with the right token', async () => {
    t = await makeTestApp({ env });
    const ok = await t.app.inject({ method: 'GET', url: '/v1/whatsapp/cloud/webhook?hub.mode=subscribe&hub.verify_token=verify-me&hub.challenge=12345' });
    expect(ok.statusCode).toBe(200);
    expect(ok.body).toBe('12345');
    const bad = await t.app.inject({ method: 'GET', url: '/v1/whatsapp/cloud/webhook?hub.mode=subscribe&hub.verify_token=nope&hub.challenge=1' });
    expect(bad.statusCode).toBe(403);
  });

  it('POST requires a valid X-Hub-Signature-256 and handles STOP/START', async () => {
    t = await makeTestApp({ env });
    const payload = (text: string) =>
      JSON.stringify({
        object: 'whatsapp_business_account',
        entry: [{ id: '1', changes: [{ field: 'messages', value: { messages: [{ from: '15551234567', id: 'wamid', type: 'text', text: { body: text } }] } }] }],
      });
    const sign = (body: string) => `sha256=${createHmac('sha256', 'app-secret').update(body).digest('hex')}`;

    const body = payload('STOP');
    const unsigned = await t.app.inject({ method: 'POST', url: '/v1/whatsapp/cloud/webhook', headers: { 'content-type': 'application/json' }, payload: body });
    expect(unsigned.statusCode).toBe(401);
    const forged = await t.app.inject({
      method: 'POST',
      url: '/v1/whatsapp/cloud/webhook',
      headers: { 'content-type': 'application/json', 'x-hub-signature-256': sign(payload('START')) },
      payload: body,
    });
    expect(forged.statusCode).toBe(401);
    expect(t.services.optout.isBlocked('+15551234567')).toBe(false);

    const ok = await t.app.inject({ method: 'POST', url: '/v1/whatsapp/cloud/webhook', headers: { 'content-type': 'application/json', 'x-hub-signature-256': sign(body) }, payload: body });
    expect(ok.statusCode).toBe(200);
    expect(t.services.optout.isBlocked('+15551234567')).toBe(true);

    const start = payload('start');
    await t.app.inject({ method: 'POST', url: '/v1/whatsapp/cloud/webhook', headers: { 'content-type': 'application/json', 'x-hub-signature-256': sign(start) }, payload: start });
    expect(t.services.optout.isBlocked('+15551234567')).toBe(false);
  });
});

describe('Play RTDN', () => {
  const rtdnBody = (token: string) => ({
    message: {
      data: Buffer.from(
        JSON.stringify({ version: '1.0', packageName: 'com.dndbypass.urgentring', subscriptionNotification: { notificationType: 3, purchaseToken: token } }),
      ).toString('base64'),
      messageId: '1',
    },
    subscription: 'projects/x/subscriptions/y',
  });

  it('is disabled (404) when no auth is configured', async () => {
    t = await makeTestApp();
    expect((await t.app.inject({ method: 'POST', url: '/v1/billing/rtdn', payload: rtdnBody('x') })).statusCode).toBe(404);
  });

  it('verifies the Pub/Sub OIDC token and refreshes the entitlement', async () => {
    const verifyOidc = vi.fn(async (tok: string) => (tok === 'good-jwt' ? { email: 'pubsub@proj.iam.gserviceaccount.com', email_verified: true } : null));
    t = await makeTestApp({
      env: { RTDN_AUDIENCE: 'https://api.example.com/v1/billing/rtdn', RTDN_SERVICE_ACCOUNT_EMAIL: 'pubsub@proj.iam.gserviceaccount.com' },
      deps: { verifyOidc },
    });
    const d = await register(t);
    t.play.subs['tok-purchase-1'] = activeSub('urgentring_basic_monthly');
    await t.app.inject({ method: 'POST', url: '/v1/billing/verify', headers: d.auth, payload: { productId: 'urgentring_basic_monthly', purchaseToken: 'tok-purchase-1' } });
    expect(t.services.entitlements.tierOf(d.deviceId)).toBe('basic');

    const noAuth = await t.app.inject({ method: 'POST', url: '/v1/billing/rtdn', payload: rtdnBody('tok-purchase-1') });
    expect(noAuth.statusCode).toBe(401);

    // Subscription got cancelled and expired.
    t.play.subs['tok-purchase-1'] = activeSub('urgentring_basic_monthly', { subscriptionState: 'SUBSCRIPTION_STATE_EXPIRED' }, -1);
    const ok = await t.app.inject({ method: 'POST', url: '/v1/billing/rtdn', headers: { authorization: 'Bearer good-jwt' }, payload: rtdnBody('tok-purchase-1') });
    expect(ok.statusCode).toBe(204);
    expect(verifyOidc).toHaveBeenCalledWith('good-jwt', 'https://api.example.com/v1/billing/rtdn');
    expect(t.services.entitlements.tierOf(d.deviceId)).toBe('free');
  });

  it('accepts a shared secret alternative and handles voided purchases', async () => {
    t = await makeTestApp({ env: { RTDN_SHARED_SECRET: 's3cret' } });
    const d = await register(t);
    t.play.subs['tok-purchase-2'] = activeSub('urgentring_pro_monthly');
    await t.app.inject({ method: 'POST', url: '/v1/billing/verify', headers: d.auth, payload: { productId: 'urgentring_pro_monthly', purchaseToken: 'tok-purchase-2' } });
    expect(t.services.entitlements.tierOf(d.deviceId)).toBe('pro');
    expect((await t.app.inject({ method: 'POST', url: '/v1/billing/rtdn?secret=wrong', payload: rtdnBody('tok-purchase-2') })).statusCode).toBe(401);
    const voided = {
      message: {
        data: Buffer.from(JSON.stringify({ packageName: 'com.dndbypass.urgentring', voidedPurchaseNotification: { purchaseToken: 'tok-purchase-2', productType: 1 } })).toString('base64'),
      },
    };
    expect((await t.app.inject({ method: 'POST', url: '/v1/billing/rtdn?secret=s3cret', payload: voided })).statusCode).toBe(204);
    expect(t.services.entitlements.tierOf(d.deviceId)).toBe('free');
  });
});

describe('Telegram link codes', () => {
  it('are single use, expire, are attempt-limited, and cap chats', async () => {
    let now = Date.now();
    t = await makeTestApp({ deps: { now: () => now } });
    const d = await register(t);
    t.services.entitlements.grant(d.deviceId, 'basic', 30);
    const tg = t.services.telegram;

    const free = await register(t);
    expect((await t.app.inject({ method: 'POST', url: '/v1/telegram/link', headers: free.auth })).statusCode).toBe(403);

    const c1 = tg.createLinkCode(d.deviceId).code;
    const c2 = tg.createLinkCode(d.deviceId).code;
    expect(tg.redeem('1', 'private', c1)).toMatch(/invalid or has expired/); // superseded
    expect(tg.redeem('1', 'private', c2.toLowerCase())).toMatch(/^Linked/);
    expect(tg.redeem('2', 'private', c2)).toMatch(/invalid/); // single use

    const c3 = tg.createLinkCode(d.deviceId).code;
    now += 16 * 60_000;
    expect(tg.redeem('3', 'group', c3)).toMatch(/invalid/); // expired

    // Attempt limit: after 5 failures the chat is ignored, even with a valid code.
    for (let i = 0; i < 5; i++) tg.redeem('9', 'private', 'WRONGCODE' + i);
    const c4 = tg.createLinkCode(d.deviceId).code;
    expect(tg.redeem('9', 'private', c4)).toBeNull();

    // Max 3 chats.
    expect(tg.redeem('4', 'group', c4)).toMatch(/^Linked/);
    expect(tg.redeem('5', 'group', tg.createLinkCode(d.deviceId).code)).toMatch(/^Linked/);
    expect(tg.redeem('6', 'group', tg.createLinkCode(d.deviceId).code)).toMatch(/already has 3/);
    expect(tg.links(d.deviceId).map((c) => c.chatId)).toEqual(['1', '4', '5']);

    // Only the hash is stored.
    const rows = t.db.prepare('SELECT code_hash FROM telegram_codes').all() as { code_hash: string }[];
    expect(rows.every((r) => r.code_hash.length === 64)).toBe(true);

    // /unlink and DELETE.
    expect(tg.unlinkChat('1')).toBe(1);
    expect((await t.app.inject({ method: 'DELETE', url: '/v1/telegram/link', headers: d.auth, payload: { chatId: '4' } })).statusCode).toBe(204);
    expect(tg.links(d.deviceId).map((c) => c.chatId)).toEqual(['5']);
  });

  it('removes a chat link when the bot is blocked', async () => {
    t = await makeTestApp();
    const d = await register(t);
    t.services.entitlements.grant(d.deviceId, 'basic', 30);
    t.services.telegram.redeem('55', 'private', t.services.telegram.createLinkCode(d.deviceId).code);
    (t.tg.sender.sendLocation as any).mockRejectedValueOnce(Object.assign(new Error('Forbidden'), { error_code: 403, description: 'Forbidden: bot was blocked by the user' }));
    const r = await t.services.telegram.send(d.deviceId, 1, 2, undefined, 'x');
    expect(r).toEqual({ status: 'failed', error: 'telegram_not_linked' });
    expect(t.services.telegram.links(d.deviceId)).toEqual([]);
  });
});
