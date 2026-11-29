import { afterEach, describe, expect, it } from 'vitest';
import { activeSub, addOpenPoolNumber, makeTestApp, register, sendPayload, type TestApp } from './helpers.js';

let t: TestApp;
afterEach(async () => {
  t?.services.pool?.stop();
  t?.services.userLinks?.stop();
  await t?.app.close();
});

describe('devices + auth', () => {
  it('registers and authenticates; stores only token hash', async () => {
    t = await makeTestApp();
    const d = await register(t);
    expect(d.token.startsWith(`${d.deviceId}.`)).toBe(true);
    const row = t.db.prepare('SELECT token_hash FROM devices WHERE id = ?').get(d.deviceId) as { token_hash: string };
    expect(row.token_hash).not.toContain(d.token.split('.')[1]);

    const me = await t.app.inject({ method: 'GET', url: '/v1/me', headers: d.auth });
    expect(me.statusCode).toBe(200);
    expect(me.json().tier).toBe('free');
    expect(me.json().channels.whatsapp.available).toBe(false);

    const bad = await t.app.inject({ method: 'GET', url: '/v1/me', headers: { authorization: `Bearer ${d.deviceId}.wrongwrongwrongwrongwrong` } });
    expect(bad.statusCode).toBe(401);
    expect(bad.json().error.code).toBe('unauthorized');
    expect((await t.app.inject({ method: 'GET', url: '/v1/me' })).statusCode).toBe(401);
  });

  it('rate-limits registrations per IP', async () => {
    t = await makeTestApp({ env: { DEVICE_REGISTRATIONS_PER_IP_PER_HOUR: '2' } });
    await register(t);
    await register(t);
    const r = await t.app.inject({ method: 'POST', url: '/v1/devices', payload: {} });
    expect(r.statusCode).toBe(429);
    expect(r.json().error.code).toBe('rate_limited');
  });

  it('rejects oversized bodies and unknown fields', async () => {
    t = await makeTestApp();
    const d = await register(t);
    const big = await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: { ...sendPayload(), pad: 'x'.repeat(10_000) } });
    expect(big.statusCode).toBe(413);
    const extra = await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: { ...sendPayload(), text: 'free text' } });
    expect(extra.statusCode).toBe(400);
  });
});

describe('billing', () => {
  it('verifies a Basic subscription with Google, acknowledges, and sets tier', async () => {
    t = await makeTestApp();
    const d = await register(t);
    t.play.subs['tok-basic-1'] = activeSub('urgentring_basic_monthly', { externalAccountIdentifiers: { obfuscatedExternalAccountId: d.deviceId } });
    const r = await t.app.inject({
      method: 'POST',
      url: '/v1/billing/verify',
      headers: d.auth,
      payload: { productId: 'urgentring_basic_monthly', purchaseToken: 'tok-basic-1' },
    });
    expect(r.statusCode).toBe(200);
    expect(r.json()).toMatchObject({ tier: 'basic', acknowledged: true, productId: 'urgentring_basic_monthly' });
    expect(t.play.acknowledge).toHaveBeenCalledWith('urgentring_basic_monthly', 'tok-basic-1');
    const stored = t.db.prepare('SELECT token_hash FROM entitlements').get() as { token_hash: string };
    expect(stored.token_hash).not.toBe('tok-basic-1');
  });

  it('rejects unknown tokens, test purchases, expired subs and foreign purchases', async () => {
    t = await makeTestApp();
    const a = await register(t);
    const b = await register(t);
    const verify = (auth: Record<string, string>, token: string, extra = {}) =>
      t.app.inject({ method: 'POST', url: '/v1/billing/verify', headers: auth, payload: { productId: 'urgentring_pro_monthly', purchaseToken: token, ...extra } });

    expect((await verify(a.auth, 'unknown-token')).json().error.code).toBe('purchase_invalid');

    t.play.subs['tok-test-purchase'] = activeSub('urgentring_pro_monthly', { testPurchase: {} });
    expect((await verify(a.auth, 'tok-test-purchase')).json().error.code).toBe('purchase_invalid');

    t.play.subs['tok-expired'] = activeSub('urgentring_pro_monthly', { subscriptionState: 'SUBSCRIPTION_STATE_EXPIRED' }, -1);
    expect((await verify(a.auth, 'tok-expired')).statusCode).toBe(422);

    t.play.subs['tok-a-purchase'] = activeSub('urgentring_pro_monthly', { externalAccountIdentifiers: { obfuscatedExternalAccountId: a.deviceId } });
    expect((await verify(a.auth, 'tok-a-purchase')).json().tier).toBe('pro');
    expect((await verify(b.auth, 'tok-a-purchase')).json().error.code).toBe('purchase_mismatch');
    // Restore is refused while the purchasing install is still in use (anti token-replay)...
    const busy = await verify(b.auth, 'tok-a-purchase', { restore: true });
    expect(busy.statusCode).toBe(409);
    expect(busy.json().error.code).toBe('purchase_in_use');
    // ...and moves the entitlement once that install has been idle for RESTORE_PREV_DEVICE_IDLE_MS.
    t.db.prepare('UPDATE devices SET last_seen_at = 0 WHERE id = ?').run(a.deviceId);
    expect((await verify(b.auth, 'tok-a-purchase', { restore: true })).json().tier).toBe('pro');
    expect(t.services.entitlements.tierOf(a.deviceId)).toBe('free');
    expect(t.services.entitlements.tierOf(b.deviceId)).toBe('pro');
  });
});

describe('send: tier enforcement and anti-abuse', () => {
  it('free tier cannot send (403)', async () => {
    t = await makeTestApp();
    const d = await register(t);
    const r = await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: sendPayload({ channels: ['whatsapp', 'telegram'] }) });
    expect(r.statusCode).toBe(403);
    expect(r.json().error).toMatchObject({ code: 'tier_required', requiredTier: 'basic' });
  });

  it('basic sends via the shared pool: native location + fixed text', async () => {
    t = await makeTestApp();
    const d = await register(t);
    t.services.entitlements.grant(d.deviceId, 'basic', 30);
    const { sock } = await addOpenPoolNumber(t, '+447700900001');

    const r = await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: sendPayload() });
    expect(r.statusCode).toBe(200);
    expect(r.json().results).toEqual([{ channel: 'whatsapp', status: 'sent', route: 'pool' }]);
    expect(sock.sent).toHaveLength(2);
    expect(sock.sent[0]!.jid).toBe('15551234567@s.whatsapp.net');
    expect(sock.sent[0]!.content.location).toMatchObject({ degreesLatitude: 40.71278, degreesLongitude: -74.00597, accuracyInMeters: 12 });
    expect(sock.sent[1]!.content.text).toMatch(/^Alex missed your call\. Their location: https:\/\/maps\.google\.com\/\?q=40\.71278,-74\.00597 \(±12 m, \d\d:\d\d UTC\)\. Sent automatically by Urgent Ring\. Reply STOP to stop these messages\.$/);

    // Cloud API is never used for Basic even if configured.
    expect(t.fetchImpl).not.toHaveBeenCalled();
    // No coordinates or raw numbers persisted.
    const dump = JSON.stringify(t.db.prepare('SELECT * FROM send_log').all());
    expect(dump).not.toContain('15551234567');
    expect(dump).not.toContain('40.71');
  });

  it('validates input', async () => {
    t = await makeTestApp();
    const d = await register(t);
    t.services.entitlements.grant(d.deviceId, 'basic', 30);
    const bad = async (over: Record<string, unknown>) =>
      (await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: sendPayload(over) })).statusCode;
    expect(await bad({ to: '5551234567' })).toBe(400);
    expect(await bad({ to: undefined })).toBe(400);
    expect(await bad({ lat: 91 })).toBe(400);
    expect(await bad({ senderName: 'Get rich at scam.biz' })).toBe(400);
    expect(await bad({ fixTime: new Date(Date.now() - 2 * 86_400_000).toISOString() })).toBe(400);
    expect(await bad({ timeZone: 'Mars/Olympus' })).toBe(400);
    expect(await bad({ channels: ['whatsapp', 'whatsapp'] })).toBe(400);
  });

  it('enforces per-recipient, distinct-recipient and name-change limits; honours blocklist', async () => {
    t = await makeTestApp({ env: { RECIPIENT_LIMIT_PER_HOUR: '2', DEVICE_MAX_RECIPIENTS_PER_DAY: '2', SENDER_NAME_CHANGES_PER_DAY: '1' } });
    const d = await register(t);
    t.services.entitlements.grant(d.deviceId, 'basic', 30);
    await addOpenPoolNumber(t, '+447700900001');
    const send = async (over: Record<string, unknown> = {}) =>
      (await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: sendPayload(over) })).json();

    expect((await send()).results[0].status).toBe('sent');
    expect((await send()).results[0].status).toBe('sent');
    expect((await send()).results[0]).toMatchObject({ status: 'skipped', error: 'rate_limited' });

    expect((await send({ to: '+15550000002' })).results[0].status).toBe('sent');
    expect((await send({ to: '+15550000003' })).results[0]).toMatchObject({ status: 'skipped', error: 'rate_limited' });

    expect((await send({ to: '+15550000002', senderName: 'Alexander' })).results[0].status).toBe('sent');
    expect((await send({ to: '+15550000002', senderName: 'Bob' })).error.code).toBe('sender_name_locked');

    t.services.optout.block('+15550000002', 'test');
    expect((await send({ to: '+15550000002', senderName: 'Alexander' })).results[0]).toMatchObject({ status: 'skipped', error: 'recipient_opted_out' });
  });

  it('reports not_on_whatsapp and supports idempotent retries', async () => {
    t = await makeTestApp();
    const d = await register(t);
    t.services.entitlements.grant(d.deviceId, 'basic', 30);
    const { sock } = await addOpenPoolNumber(t, '+447700900001');
    sock.notOnWhatsApp.add('15559990000');
    const r1 = await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: sendPayload({ to: '+15559990000' }) });
    expect(r1.json().results[0]).toMatchObject({ status: 'failed', error: 'not_on_whatsapp' });

    const p = sendPayload({ idempotencyKey: 'retry-key-0001' });
    const a = await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: p });
    const b = await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: p });
    expect(b.json()).toEqual(a.json());
    expect(sock.sent.length).toBe(2); // only one location+text pair
  });

  it('telegram: requires a linked chat, then sends location + text', async () => {
    t = await makeTestApp();
    const d = await register(t);
    t.services.entitlements.grant(d.deviceId, 'basic', 30);
    const p = sendPayload({ channels: ['telegram'], to: undefined });
    let r = await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: p });
    expect(r.json().results[0]).toMatchObject({ status: 'skipped', error: 'telegram_not_linked' });

    const link = (await t.app.inject({ method: 'POST', url: '/v1/telegram/link', headers: d.auth })).json();
    expect(link.deepLink).toBe(`https://t.me/UrgentRingBot?start=${link.code}`);
    expect(t.services.telegram.redeem('777', 'private', link.code)).toMatch(/^Linked/);

    r = await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: p });
    expect(r.json().results[0]).toEqual({ channel: 'telegram', status: 'sent', chats: 1 });
    expect(t.tg.calls[0]).toMatchObject({ type: 'location', chatId: '777', args: [40.712776, -74.005974, { horizontal_accuracy: 12 }] });
    expect(t.tg.calls[1]!.args[0]).toMatch(/^Urgent Ring: Alex missed a call\./);

    const st = (await t.app.inject({ method: 'GET', url: '/v1/telegram/link', headers: d.auth })).json();
    expect(st).toEqual({ linked: true, chats: [{ chatId: '777', type: 'private' }] });
  });
});

describe('pro routing', () => {
  it('uses Cloud API template when no own number is linked, then own number once linked', async () => {
    t = await makeTestApp({ env: { WA_CLOUD_ENABLED: 'true', WA_CLOUD_TOKEN: 'waba-token', WA_CLOUD_PHONE_NUMBER_ID: '1234567890' } });
    const d = await register(t);
    t.services.entitlements.grant(d.deviceId, 'pro', 30);
    await addOpenPoolNumber(t, '+447700900001');

    let r = await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: sendPayload() });
    expect(r.json().results[0]).toEqual({ channel: 'whatsapp', status: 'sent', route: 'cloud_api' });
    const [url, init] = (t.fetchImpl.mock.calls[0] as unknown as [string, { body: string; headers: Record<string, string> }]);
    expect(url).toBe('https://graph.facebook.com/v23.0/1234567890/messages');
    expect(init.headers.Authorization).toBe('Bearer waba-token');
    const body = JSON.parse(init.body);
    expect(body).toMatchObject({
      messaging_product: 'whatsapp',
      to: '15551234567',
      type: 'template',
      template: { name: 'missed_call_location', language: { code: 'en' } },
    });
    expect(body.template.components[0].parameters[0]).toEqual({ type: 'text', text: 'Alex' });
    expect(body.template.components[0].parameters[1].text).toMatch(/^https:\/\/maps\.google\.com\/\?q=40\.71278,-74\.00597 \(±12 m/);

    // Link own number via pairing code.
    const link = await t.app.inject({ method: 'POST', url: '/v1/whatsapp/link', headers: d.auth, payload: { phoneNumber: '+447700900321' } });
    expect(link.statusCode).toBe(200);
    expect(link.json()).toMatchObject({ status: 'pairing', pairingCode: 'ABCD-1234' });
    const own = t.wa.last();
    expect(own.requestPairingCode).toHaveBeenCalledWith('447700900321');
    expect((await t.app.inject({ method: 'GET', url: '/v1/whatsapp/link', headers: d.auth })).json().status).toBe('pairing');
    own.open();
    const st = (await t.app.inject({ method: 'GET', url: '/v1/whatsapp/link', headers: d.auth })).json();
    expect(st).toEqual({ status: 'open', phoneMasked: '+44•••••••321' });

    r = await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: sendPayload({ to: '+15550000009' }) });
    expect(r.json().results[0]).toEqual({ channel: 'whatsapp', status: 'sent', route: 'own' });
    expect(own.sent).toHaveLength(2);

    // Own number fails transiently -> falls back to Cloud API.
    own.failSends = true;
    r = await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: sendPayload({ to: '+15550000008' }) });
    expect(r.json().results[0].route).toBe('cloud_api');

    // Cloud API down -> pool.
    t.fetchImpl.mockImplementation(async () => ({ ok: false, status: 503, json: async () => ({}) }));
    r = await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: sendPayload({ to: '+15550000007' }) });
    expect(r.json().results[0].route).toBe('pool');

    // STOP on the user's own number from a recent recipient blocks only for this device.
    own.emit('messages.upsert', { type: 'notify', messages: [{ key: { remoteJid: '15550000009@s.whatsapp.net' }, message: { conversation: 'STOP' } }] });
    expect(t.services.optout.isBlocked('+15550000009', d.deviceId)).toBe(true);
    expect(t.services.optout.isBlocked('+15550000009')).toBe(false);

    // DELETE logs out + wipes.
    expect((await t.app.inject({ method: 'DELETE', url: '/v1/whatsapp/link', headers: d.auth })).statusCode).toBe(204);
    expect(own.loggedOut).toBe(true);
    expect(t.services.authStore.hasCreds(`user:${d.deviceId}`)).toBe(false);
  });

  it('basic cannot link own number or use cloud api', async () => {
    t = await makeTestApp({ env: { WA_CLOUD_ENABLED: 'true', WA_CLOUD_TOKEN: 'x', WA_CLOUD_PHONE_NUMBER_ID: '1' } });
    const d = await register(t);
    t.services.entitlements.grant(d.deviceId, 'basic', 30);
    const r = await t.app.inject({ method: 'POST', url: '/v1/whatsapp/link', headers: d.auth, payload: { phoneNumber: '+447700900321' } });
    expect(r.statusCode).toBe(403);
    expect(r.json().error.requiredTier).toBe('pro');
    const me = (await t.app.inject({ method: 'GET', url: '/v1/me', headers: d.auth })).json();
    expect(me.channels.whatsapp.routes).toEqual([]);
  });
});

describe('DELETE /v1/devices/me', () => {
  it('wipes everything for the device', async () => {
    t = await makeTestApp();
    const d = await register(t);
    t.services.entitlements.grant(d.deviceId, 'pro', 30);
    await addOpenPoolNumber(t, '+447700900001');
    await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: sendPayload() });
    const code = (await t.app.inject({ method: 'POST', url: '/v1/telegram/link', headers: d.auth })).json().code;
    t.services.telegram.redeem('42', 'private', code);
    await t.app.inject({ method: 'POST', url: '/v1/whatsapp/link', headers: d.auth, payload: { phoneNumber: '+447700900321' } });
    t.wa.last().open();

    const r = await t.app.inject({ method: 'DELETE', url: '/v1/devices/me', headers: d.auth });
    expect(r.statusCode).toBe(204);
    for (const table of ['devices', 'entitlements', 'telegram_links', 'telegram_codes', 'send_log', 'idempotency']) {
      const n = (t.db.prepare(`SELECT COUNT(*) AS n FROM ${table}`).get() as { n: number }).n;
      expect(n, table).toBe(0);
    }
    expect((t.db.prepare("SELECT COUNT(*) AS n FROM wa_sessions WHERE kind = 'user'").get() as { n: number }).n).toBe(0);
    expect((t.db.prepare(`SELECT COUNT(*) AS n FROM wa_auth WHERE session_key LIKE 'user:%'`).get() as { n: number }).n).toBe(0);
    expect(t.wa.last().loggedOut).toBe(true);
    expect((await t.app.inject({ method: 'GET', url: '/v1/me', headers: d.auth })).statusCode).toBe(401);
  });
});
