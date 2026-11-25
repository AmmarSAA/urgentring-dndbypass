import { afterEach, describe, expect, it, vi } from 'vitest';
import { activeSub, addOpenPoolNumber, makeTestApp, register, sendPayload, type TestApp } from './helpers.js';
import { PoolManager } from '../src/whatsapp/pool.js';
import { UserLinkManager } from '../src/whatsapp/userLinks.js';

let t: TestApp;
afterEach(async () => {
  t?.services.pool?.stop();
  t?.services.userLinks?.stop();
  await t?.app.close();
});

const loc = { lat: 1, lng: 2, name: "Alex's location" };
const tick = (ms = 10) => new Promise((r) => setTimeout(r, ms));
const count = (sql: string, ...args: unknown[]) => (t.db.prepare(sql).get(...args) as { n: number }).n;

async function basicDevice() {
  const d = await register(t);
  t.services.entitlements.grant(d.deviceId, 'basic', 30);
  return d;
}

describe('idempotency', () => {
  it('two parallel requests with the same key send only once', async () => {
    t = await makeTestApp();
    const d = await basicDevice();
    const { sock } = await addOpenPoolNumber(t, '+447700900001');
    sock.delayMs = 40;
    const p = sendPayload({ idempotencyKey: 'parallel-key-01' });
    const [a, b] = await Promise.all([
      t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: p }),
      t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: p }),
    ]);
    expect(a.json()).toEqual({ results: [{ channel: 'whatsapp', status: 'sent', route: 'pool' }] });
    expect(b.json()).toEqual(a.json());
    expect(sock.sent).toHaveLength(2); // one location + one text
    expect(count('SELECT COUNT(*) AS n FROM send_log')).toBe(1);
  });
});

describe('abuse limits count every attempt', () => {
  it('caps not_on_whatsapp lookups per day and gives the pool its window back', async () => {
    t = await makeTestApp({ env: { DEVICE_NOT_ON_WA_PER_DAY: '2' } });
    const d = await basicDevice();
    const { sock } = await addOpenPoolNumber(t, '+447700900001');
    for (const n of ['15559990001', '15559990002', '15559990003']) sock.notOnWhatsApp.add(n);
    const send = async (to: string, auth = d.auth) =>
      (await t.app.inject({ method: 'POST', url: '/v1/send', headers: auth, payload: sendPayload({ to }) })).json().results[0];

    expect(await send('+15559990001')).toMatchObject({ status: 'failed', error: 'not_on_whatsapp' });
    expect(await send('+15559990002')).toMatchObject({ status: 'failed', error: 'not_on_whatsapp' });
    expect(await send('+15559990003')).toMatchObject({ status: 'skipped', error: 'rate_limited' });
    // Misses do not use up the shared number's per-minute/hour/day budget.
    expect(count('SELECT COUNT(*) AS n FROM pool_sends')).toBe(0);
    expect(count("SELECT COUNT(*) AS n FROM send_log WHERE status = 'not_on_whatsapp'")).toBe(2);

    // A known miss is answered from the negative cache, without another contact lookup.
    const other = await basicDevice();
    const lookups = vi.spyOn(sock, 'onWhatsApp');
    expect(await send('+15559990001', other.auth)).toMatchObject({ status: 'failed', error: 'not_on_whatsapp' });
    expect(lookups).not.toHaveBeenCalled();
  });

  it('failed attempts count toward the hourly device limit', async () => {
    t = await makeTestApp({ env: { DEVICE_LIMIT_PER_HOUR: '2' } });
    const d = await basicDevice();
    const { sock } = await addOpenPoolNumber(t, '+447700900001');
    sock.notOnWhatsApp.add('15559990001');
    sock.notOnWhatsApp.add('15559990002');
    const send = async (to: string) =>
      (await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: sendPayload({ to }) })).json().results[0];
    expect((await send('+15559990001')).error).toBe('not_on_whatsapp');
    expect((await send('+15559990002')).error).toBe('not_on_whatsapp');
    expect(await send('+15551234567')).toMatchObject({ status: 'skipped', error: 'rate_limited' });
    expect(sock.sent).toHaveLength(0);
  });
});

describe('restore (entitlement moves)', () => {
  it('limits moves, and quotas follow the subscription across installs and wipes', async () => {
    t = await makeTestApp({ env: { DEVICE_LIMIT_PER_HOUR: '2', ENTITLEMENT_MOVES_PER_DAY: '1' } });
    await addOpenPoolNumber(t, '+447700900001');
    const a = await register(t);
    const b = await register(t);
    const c = await register(t);
    const verify = (auth: Record<string, string>, restore = true) =>
      t.app.inject({
        method: 'POST',
        url: '/v1/billing/verify',
        headers: auth,
        payload: { productId: 'urgentring_basic_monthly', purchaseToken: 'tok-shared-1', restore },
      });
    const send = async (auth: Record<string, string>, to: string) =>
      (await t.app.inject({ method: 'POST', url: '/v1/send', headers: auth, payload: sendPayload({ to }) })).json().results[0];
    const idle = (id: string) => t.db.prepare('UPDATE devices SET last_seen_at = 0 WHERE id = ?').run(id);

    t.play.subs['tok-shared-1'] = activeSub('urgentring_basic_monthly', { externalAccountIdentifiers: { obfuscatedExternalAccountId: a.deviceId } });
    expect((await verify(a.auth, false)).json().tier).toBe('basic');
    expect((await send(a.auth, '+15550000001')).status).toBe('sent');
    expect((await send(a.auth, '+15550000002')).status).toBe('sent');

    // Move to b: allowed once a is idle; b inherits a's hourly count (2/2).
    idle(a.deviceId);
    expect((await verify(b.auth)).json().tier).toBe('basic');
    expect(await send(b.auth, '+15550000003')).toMatchObject({ status: 'skipped', error: 'rate_limited' });

    // A second move within the day is refused even with b idle.
    idle(b.deviceId);
    const again = await verify(c.auth);
    expect(again.statusCode).toBe(429);
    expect(again.json().error.code).toBe('restore_limited');
    expect(t.services.entitlements.tierOf(c.deviceId)).toBe('free');
    expect(t.services.entitlements.tierOf(b.deviceId)).toBe('basic');
  });

  it('a wiped install cannot reset quotas by restoring the purchase on a new install', async () => {
    t = await makeTestApp({ env: { DEVICE_LIMIT_PER_HOUR: '1' } });
    await addOpenPoolNumber(t, '+447700900001');
    const a = await register(t);
    t.play.subs['tok-wipe-1'] = activeSub('urgentring_basic_monthly', { externalAccountIdentifiers: { obfuscatedExternalAccountId: a.deviceId } });
    const verify = (auth: Record<string, string>, restore: boolean) =>
      t.app.inject({ method: 'POST', url: '/v1/billing/verify', headers: auth, payload: { productId: 'urgentring_basic_monthly', purchaseToken: 'tok-wipe-1', restore } });
    expect((await verify(a.auth, false)).statusCode).toBe(200);
    expect((await t.app.inject({ method: 'POST', url: '/v1/send', headers: a.auth, payload: sendPayload() })).json().results[0].status).toBe('sent');
    await t.app.inject({ method: 'DELETE', url: '/v1/devices/me', headers: a.auth });
    // The subscription's counters survive without device id or route; the keyed recipient hash stays.
    expect(count('SELECT COUNT(*) AS n FROM send_log')).toBe(1);
    expect(count("SELECT COUNT(*) AS n FROM send_log WHERE device_id != '' OR route IS NOT NULL")).toBe(0);
    expect(count('SELECT COUNT(*) AS n FROM send_log WHERE recipient_hmac IS NOT NULL')).toBe(1);

    const n = await register(t);
    expect((await verify(n.auth, true)).json().tier).toBe('basic');
    const r = (await t.app.inject({ method: 'POST', url: '/v1/send', headers: n.auth, payload: sendPayload({ to: '+15550000009' }) })).json();
    expect(r.results[0]).toMatchObject({ status: 'skipped', error: 'rate_limited' });
  });

  it('wipe + restore keeps the distinct-recipient, per-recipient and sender-name limits', async () => {
    t = await makeTestApp({ env: { DEVICE_MAX_RECIPIENTS_PER_DAY: '2', RECIPIENT_LIMIT_PER_HOUR: '2', SENDER_NAME_CHANGES_PER_DAY: '1' } });
    await addOpenPoolNumber(t, '+447700900001');
    const a = await register(t);
    t.play.subs['tok-wipe-2'] = activeSub('urgentring_basic_monthly', { externalAccountIdentifiers: { obfuscatedExternalAccountId: a.deviceId } });
    const verify = (auth: Record<string, string>, restore: boolean) =>
      t.app.inject({ method: 'POST', url: '/v1/billing/verify', headers: auth, payload: { productId: 'urgentring_basic_monthly', purchaseToken: 'tok-wipe-2', restore } });
    const send = (auth: Record<string, string>, over: Record<string, unknown>) =>
      t.app.inject({ method: 'POST', url: '/v1/send', headers: auth, payload: sendPayload(over) });
    expect((await verify(a.auth, false)).statusCode).toBe(200);
    expect((await send(a.auth, { to: '+15550000001' })).json().results[0].status).toBe('sent');
    expect((await send(a.auth, { to: '+15550000002', senderName: 'Bob' })).json().results[0].status).toBe('sent'); // 1 name change
    expect((await t.app.inject({ method: 'DELETE', url: '/v1/devices/me', headers: a.auth })).statusCode).toBe(204);
    expect(count("SELECT COUNT(*) AS n FROM subject_names WHERE subject LIKE 'ent:%'")).toBe(1);

    const n = await register(t);
    expect((await verify(n.auth, true)).json().tier).toBe('basic');
    // Sender-name lock survived: a second change today is refused.
    const locked = await send(n.auth, { to: '+15550000001', senderName: 'Carol' });
    expect(locked.statusCode).toBe(422);
    expect(locked.json().error.code).toBe('sender_name_locked');
    // Distinct-recipient cap survived: a third new recipient is refused, a known one is not.
    expect((await send(n.auth, { to: '+15550000003', senderName: 'Bob' })).json().results[0]).toMatchObject({ status: 'skipped', error: 'rate_limited' });
    expect((await send(n.auth, { to: '+15550000001', senderName: 'Bob' })).json().results[0].status).toBe('sent');
    // Per-recipient cap survived: +15550000001 has had 2 this hour.
    expect((await send(n.auth, { to: '+15550000001', senderName: 'Bob' })).json().results[0]).toMatchObject({ status: 'skipped', error: 'rate_limited' });
  });

  it('kept sender-name locks are pruned once their send_log rows expire', async () => {
    t = await makeTestApp();
    t.db.prepare("INSERT INTO subject_names (subject, sender_name_hmac) VALUES ('ent:orphan', 'h'), ('ent:live', 'h'), ('ent:held', 'h'), ('dev:x', 'h')").run();
    t.db.prepare("INSERT INTO send_log (device_id, subject, channel, status, ts) VALUES ('', 'ent:live', 'whatsapp', 'sent', ?)").run(Date.now());
    const d = await register(t);
    t.db
      .prepare(
        "INSERT INTO entitlements (device_id, tier, product_id, token_hash, state, expiry_ms, auto_renewing, acknowledged, updated_at) VALUES (?, 'basic', 'p', 'held', 'SUBSCRIPTION_STATE_ACTIVE', 0, 0, 1, 0)",
      )
      .run(d.deviceId);
    t.services.send.prune();
    const left = (t.db.prepare('SELECT subject FROM subject_names ORDER BY subject').all() as { subject: string }[]).map((r) => r.subject);
    expect(left).toEqual(['dev:x', 'ent:held', 'ent:live']);
  });

  it('two concurrent restores of one purchase cannot both pass the move limits', async () => {
    t = await makeTestApp({ env: { ENTITLEMENT_MOVES_PER_DAY: '1' } });
    const a = await register(t);
    const b = await register(t);
    const c = await register(t);
    t.play.subs['tok-race-1'] = activeSub('urgentring_basic_monthly', { externalAccountIdentifiers: { obfuscatedExternalAccountId: a.deviceId } });
    // Acknowledge is slow, so both restores pass the up-front check before either records its move.
    t.play.acknowledge.mockImplementation(() => new Promise<undefined>((r) => setTimeout(() => r(undefined), 30)));
    const verify = (auth: Record<string, string>) =>
      t.app.inject({ method: 'POST', url: '/v1/billing/verify', headers: auth, payload: { productId: 'urgentring_basic_monthly', purchaseToken: 'tok-race-1', restore: true } });
    const [rb, rc] = await Promise.all([verify(b.auth), verify(c.auth)]);
    expect([rb.statusCode, rc.statusCode].sort()).toEqual([200, 429]);
    expect(count('SELECT COUNT(*) AS n FROM entitlement_moves')).toBe(1);
    expect(count('SELECT COUNT(*) AS n FROM entitlements')).toBe(1);
  });

  it('billing verify is rate limited per device and caches unknown tokens', async () => {
    t = await makeTestApp({ env: { BILLING_VERIFY_PER_DEVICE_PER_HOUR: '3' } });
    const d = await register(t);
    const verify = () =>
      t.app.inject({ method: 'POST', url: '/v1/billing/verify', headers: d.auth, payload: { productId: 'urgentring_basic_monthly', purchaseToken: 'junk-token-123' } });
    expect((await verify()).json().error.code).toBe('purchase_invalid');
    expect((await verify()).json().error.code).toBe('purchase_invalid');
    expect(t.play.api.getSubscriptionV2).toHaveBeenCalledTimes(1);
    expect((await verify()).statusCode).toBe(422);
    expect((await verify()).statusCode).toBe(429);
    const bad = await t.app.inject({
      method: 'POST',
      url: '/v1/billing/verify',
      headers: (await register(t)).auth,
      payload: { productId: 'urgentring_basic_monthly', purchaseToken: 'not a <token>' },
    });
    expect(bad.statusCode).toBe(400);
    expect(t.play.api.getSubscriptionV2).toHaveBeenCalledTimes(1);
  });
});

describe('device wipe', () => {
  it('cancels the device\'s queued pool jobs so nothing is sent after the 204', async () => {
    t = await makeTestApp({ env: { SEND_SYNC_WAIT_MS: '5', POOL_LIMIT_PER_MINUTE: '1' } });
    const d = await basicDevice();
    const { sock } = await addOpenPoolNumber(t, '+447700900001');
    expect((await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: sendPayload() })).json().results[0].status).toBe('sent');
    const q = (await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: sendPayload({ to: '+15550000002' }) })).json();
    expect(q.results[0]).toMatchObject({ status: 'queued', route: 'pool' });
    expect(t.services.pool!.queueLength).toBe(1);

    expect((await t.app.inject({ method: 'DELETE', url: '/v1/devices/me', headers: d.auth })).statusCode).toBe(204);
    expect(t.services.pool!.queueLength).toBe(0);
    await tick(30);
    expect(sock.sent).toHaveLength(2); // only the first send
    expect(count('SELECT COUNT(*) AS n FROM send_log')).toBe(0);
    expect(t.services.send.getPending(d.deviceId, q.results[0].sendId)).toBeNull();
  });

  it('a job on the wire when its device is wiped is not retried', async () => {
    t = await makeTestApp();
    const { sock } = await addOpenPoolNumber(t, '+447700900001');
    sock.delayMs = 30;
    sock.failSends = true;
    const job = t.services.pool!.enqueue('+15550000001', loc, 'x', 'device-1');
    await tick(5);
    t.services.pool!.cancelFor('device-1');
    expect(await job).toEqual({ ok: false, error: 'cancelled' });
  });
});

describe('partial sends and shutdown', () => {
  it('a location that went out is never re-sent when only the text fails', async () => {
    t = await makeTestApp();
    const d = await basicDevice();
    const { sock } = await addOpenPoolNumber(t, '+447700900001');
    sock.failText = true;
    const r = (await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: sendPayload() })).json();
    expect(r.results[0]).toEqual({ channel: 'whatsapp', status: 'sent', route: 'pool', partial: true });
    expect(sock.sent).toHaveLength(1);
    expect(sock.sent[0]!.content.location).toBeDefined();
  });

  it('stopping the pool resolves a job awaiting retry instead of re-queueing it', async () => {
    t = await makeTestApp();
    const { sock } = await addOpenPoolNumber(t, '+447700900001');
    sock.delayMs = 30;
    sock.failSends = true;
    const job = t.services.pool!.enqueue('+15550000001', loc, 'x');
    await tick(5);
    t.services.pool!.stop();
    expect(await job).toEqual({ ok: false, error: 'shutting_down' });
  });
});

describe('pairing', () => {
  it('a socket that closes before the code is entered expires the pairing instead of logging in', async () => {
    t = await makeTestApp({ env: { WA_RECONNECT_BASE_MS: '100' } });
    const code = await t.services.pool!.add('+447700900001');
    expect(code).toBe('ABCD-1234');
    const sock = t.wa.last();
    expect(sock.authState.creds.me).toBeDefined(); // Baileys persisted creds.me
    const before = t.wa.sockets.length;
    sock.close(408); // "QR refs attempts ended"
    await tick(250);
    expect(t.wa.sockets.length).toBe(before); // no reconnect with half-made creds
    expect(t.services.pool!.status('+447700900001')).toBe('expired');
    expect(t.services.authStore.hasCreds('pool:+447700900001')).toBe(false);
    // The operator can start over.
    expect(await t.services.pool!.add('+447700900001')).toBe('ABCD-1234');
  });

  it('the 515 restart after the phone accepted the code reconnects and opens', async () => {
    t = await makeTestApp();
    await t.services.pool!.add('+447700900001');
    const sock = t.wa.last();
    sock.authState.creds.registered = true; // link_code_companion_reg / pair-success
    sock.emit('creds.update', {});
    sock.close(515);
    expect(t.wa.sockets.length).toBe(2);
    t.wa.last().open();
    expect(t.services.pool!.status('+447700900001')).toBe('open');
  });

  it('the pairing timeout does not wipe a registered link that is mid-restart', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    try {
      t = await makeTestApp({ env: { WA_PAIRING_TIMEOUT_MS: '10000' } });
      await t.services.pool!.add('+447700900001');
      const sock = t.wa.last();
      sock.authState.creds.registered = true;
      sock.emit('creds.update', {});
      sock.close(500); // transient close after pair-success: the reconnect waits on backoff
      vi.advanceTimersByTime(10_000);
      expect(t.services.authStore.hasCreds('pool:+447700900001')).toBe(true);
      expect(t.services.pool!.status('+447700900001')).toBe('connecting');
      vi.runOnlyPendingTimers(); // the backoff reconnect
      t.wa.last().open();
      expect(t.services.pool!.status('+447700900001')).toBe('open');
    } finally {
      vi.useRealTimers();
    }
  });

  it('the pairing timeout still expires a link the phone never confirmed', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    try {
      t = await makeTestApp({ env: { WA_PAIRING_TIMEOUT_MS: '10000' } });
      await t.services.pool!.add('+447700900001');
      vi.advanceTimersByTime(10_000);
      expect(t.services.pool!.status('+447700900001')).toBe('expired');
      expect(t.services.authStore.hasCreds('pool:+447700900001')).toBe(false);
    } finally {
      vi.useRealTimers();
    }
  });

  it('user link: interrupted pairing shows expired and can be retried; expiresInSec fits the window', async () => {
    t = await makeTestApp();
    const d = await register(t);
    t.services.entitlements.grant(d.deviceId, 'pro', 30);
    const link = () => t.app.inject({ method: 'POST', url: '/v1/whatsapp/link', headers: d.auth, payload: { phoneNumber: '+447700900321' } });
    const r = await link();
    expect(r.statusCode).toBe(200);
    expect(r.json().expiresInSec).toBeLessThanOrEqual(t.cfg.WA_PAIRING_TIMEOUT_MS / 1000);
    expect((await link()).statusCode).toBe(409);
    t.wa.last().close(428);
    expect((await t.app.inject({ method: 'GET', url: '/v1/whatsapp/link', headers: d.auth })).json().status).toBe('expired');
    expect((await link()).statusCode).toBe(200);
  });

  it('a restart mid-pairing leaves no stuck "pairing" rows', async () => {
    t = await makeTestApp();
    const d = await register(t);
    t.services.entitlements.grant(d.deviceId, 'pro', 30);
    const ts = Date.now();
    const ins = t.db.prepare(
      "INSERT INTO wa_sessions (key, kind, device_id, phone, phone_masked, status, created_at, updated_at) VALUES (?, ?, ?, ?, 'x', 'pairing', ?, ?)",
    );
    ins.run(UserLinkManager.keyFor(d.deviceId), 'user', d.deviceId, null, ts, ts);
    ins.run(PoolManager.keyFor('+447700900009'), 'pool', null, '+447700900009', ts, ts);

    // Before restore: no live session, so the stored 'pairing' is reported as dead.
    expect((await t.app.inject({ method: 'GET', url: '/v1/whatsapp/link', headers: d.auth })).json().status).toBe('expired');
    expect(t.services.pool!.status('+447700900009')).toBe('expired');

    await t.services.userLinks!.restore(0);
    await t.services.pool!.restore(0);
    const statuses = t.db.prepare('SELECT status FROM wa_sessions').all() as { status: string }[];
    expect(statuses.map((s) => s.status)).toEqual(['expired', 'expired']);
    const r = await t.app.inject({ method: 'POST', url: '/v1/whatsapp/link', headers: d.auth, payload: { phoneNumber: '+447700900321' } });
    expect(r.statusCode).toBe(200);
  });
});

describe('opt-out keywords inside message wrappers', () => {
  it('STOP sent with disappearing messages or view-once is honoured', async () => {
    t = await makeTestApp();
    const { sock } = await addOpenPoolNumber(t, '+447700900001');
    sock.emit('messages.upsert', {
      type: 'notify',
      messages: [{ key: { remoteJid: '15551110001@s.whatsapp.net' }, message: { ephemeralMessage: { message: { conversation: 'STOP' } } } }],
    });
    sock.emit('messages.upsert', {
      type: 'notify',
      messages: [
        {
          key: { remoteJid: '15551110002@s.whatsapp.net' },
          message: { viewOnceMessageV2: { message: { extendedTextMessage: { text: ' stop ' } } } },
        },
      ],
    });
    expect(t.services.optout.isBlocked('+15551110001')).toBe(true);
    expect(t.services.optout.isBlocked('+15551110002')).toBe(true);
  });
});

describe('rate-limit keys', () => {
  it('unauthenticated requests are keyed on IP, so forged device ids neither mint buckets nor lock out a victim', async () => {
    t = await makeTestApp({ env: { REQUESTS_PER_DEVICE_PER_MINUTE: '3' } });
    const victim = await register(t);
    const bogus = (id: string) => ({ authorization: `Bearer ${id}.wrongwrongwrongwrongwrong` });
    const codes: number[] = [];
    for (let i = 0; i < 4; i++) {
      const id = i % 2 ? victim.deviceId : crypto.randomUUID();
      codes.push((await t.app.inject({ method: 'GET', url: '/v1/me', headers: bogus(id) })).statusCode);
    }
    expect(codes).toEqual([401, 401, 401, 429]);
    // The victim's own bucket is untouched.
    expect((await t.app.inject({ method: 'GET', url: '/v1/me', headers: victim.auth })).statusCode).toBe(200);
  });
});

describe('Cloud API webhook hardening', () => {
  it('rejects requests without a well-formed signature before parsing the body', async () => {
    t = await makeTestApp({ env: { WA_CLOUD_APP_SECRET: 'app-secret' } });
    const r = await t.app.inject({
      method: 'POST',
      url: '/v1/whatsapp/cloud/webhook',
      headers: { 'content-type': 'application/json' },
      payload: '{not json',
    });
    expect(r.statusCode).toBe(401);
    const bad = await t.app.inject({
      method: 'POST',
      url: '/v1/whatsapp/cloud/webhook',
      headers: { 'content-type': 'application/json', 'x-hub-signature-256': 'sha256=nothex' },
      payload: '{}',
    });
    expect(bad.statusCode).toBe(401);
  });
});
