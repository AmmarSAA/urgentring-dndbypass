import { afterEach, describe, expect, it } from 'vitest';
import { addOpenPoolNumber, makeTestApp, type TestApp } from './helpers.js';

let t: TestApp;
afterEach(async () => {
  t?.services.pool?.stop();
  await t?.app.close();
});

const loc = { lat: 1, lng: 2, name: "Alex's location" };

describe('shared number pool', () => {
  it('prints a pairing code and stores encrypted auth', async () => {
    t = await makeTestApp();
    const { code, sock } = await addOpenPoolNumber(t, '+447700900001');
    expect(code).toBe('ABCD-1234');
    expect(sock.requestPairingCode).toHaveBeenCalledWith('447700900001');
    expect(t.services.pool!.status('+447700900001')).toBe('open');
    expect(t.services.authStore.hasCreds('pool:+447700900001')).toBe(true);
  });

  it('rotates across numbers (least used first)', async () => {
    t = await makeTestApp();
    const a = await addOpenPoolNumber(t, '+447700900001');
    const b = await addOpenPoolNumber(t, '+447700900002');
    for (let i = 0; i < 4; i++) {
      const o = await t.services.pool!.enqueue(`+1555000000${i}`, loc, 'text');
      expect(o.ok).toBe(true);
    }
    expect(a.sock.sent.length / 2).toBe(2);
    expect(b.sock.sent.length / 2).toBe(2);
  });

  it('enforces per-number per-minute limit by queueing', async () => {
    t = await makeTestApp({ env: { POOL_LIMIT_PER_MINUTE: '1', POOL_QUEUE_MAX_WAIT_MS: '1000' } });
    const a = await addOpenPoolNumber(t, '+447700900001');
    expect((await t.services.pool!.enqueue('+15550000001', loc, 'x')).ok).toBe(true);
    // Second message cannot go out within the minute and times out of the queue.
    const o = await t.services.pool!.enqueue('+15550000002', loc, 'x');
    expect(o).toEqual({ ok: false, error: 'pool_unavailable' });
    expect(a.sock.sent.length).toBe(2);
    const h = t.services.pool!.health()[0]!;
    expect(h.window.minute).toBe(1);
    expect(h.sentTotal).toBe(1);
  });

  it('takes logged-out and banned numbers out of rotation and wipes their auth', async () => {
    t = await makeTestApp();
    const a = await addOpenPoolNumber(t, '+447700900001');
    const b = await addOpenPoolNumber(t, '+447700900002');
    a.sock.close(401);
    b.sock.close(403);
    expect(t.services.pool!.status('+447700900001')).toBe('logged_out');
    expect(t.services.pool!.status('+447700900002')).toBe('banned');
    expect(t.services.authStore.hasCreds('pool:+447700900001')).toBe(false);
    expect(t.services.pool!.hasCapacity).toBe(false);
    expect(await t.services.pool!.enqueue('+15550000001', loc, 'x')).toEqual({ ok: false, error: 'pool_unavailable' });
  });

  it('reconnects with backoff after a transient close and restores on boot', async () => {
    t = await makeTestApp({ env: { WA_RECONNECT_BASE_MS: '100' } });
    const a = await addOpenPoolNumber(t, '+447700900001');
    const before = t.wa.sockets.length;
    a.sock.close(428);
    expect(t.services.pool!.status('+447700900001')).toBe('connecting');
    await new Promise((r) => setTimeout(r, 300));
    expect(t.wa.sockets.length).toBe(before + 1);
    t.wa.last().open();
    expect(t.services.pool!.status('+447700900001')).toBe('open');

    // restartRequired reconnects immediately.
    t.wa.last().close(515);
    expect(t.wa.sockets.length).toBe(before + 2);

    // Simulate a reboot: a fresh manager restores sessions that have stored creds.
    t.services.pool!.stop();
    const { PoolManager } = await import('../src/whatsapp/pool.js');
    const pm = new PoolManager(t.db, t.cfg, (t.services.pool as any).deps, t.services.optout, (t.services.pool as any).log);
    const n = t.wa.sockets.length;
    await pm.restore(0);
    await new Promise((r) => setTimeout(r, 20));
    expect(t.wa.sockets.length).toBe(n + 1);
    expect(t.wa.last().requestPairingCode).not.toHaveBeenCalled();
    pm.stop();
  });

  it('STOP from a recipient blocks globally; START unblocks', async () => {
    t = await makeTestApp();
    const a = await addOpenPoolNumber(t, '+447700900001');
    a.sock.emit('messages.upsert', { type: 'notify', messages: [{ key: { remoteJid: '15551234567@s.whatsapp.net' }, message: { conversation: 'Stop' } }] });
    expect(t.services.optout.isBlocked('+15551234567')).toBe(true);
    await new Promise((r) => setImmediate(r));
    expect(a.sock.sent.at(-1)!.content.text).toMatch(/no longer receive/);

    // LID sender resolved through remoteJidAlt.
    a.sock.emit('messages.upsert', {
      type: 'notify',
      messages: [{ key: { remoteJid: '123456@lid', remoteJidAlt: '15550000001@s.whatsapp.net' }, message: { extendedTextMessage: { text: 'STOP' } } }],
    });
    expect(t.services.optout.isBlocked('+15550000001')).toBe(true);

    a.sock.emit('messages.upsert', { type: 'notify', messages: [{ key: { remoteJid: '15551234567@s.whatsapp.net' }, message: { conversation: 'START' } }] });
    expect(t.services.optout.isBlocked('+15551234567')).toBe(false);

    // Ignored: own messages, groups, non-keywords, history appends.
    a.sock.emit('messages.upsert', { type: 'notify', messages: [{ key: { remoteJid: '15552222222@s.whatsapp.net', fromMe: true }, message: { conversation: 'STOP' } }] });
    a.sock.emit('messages.upsert', { type: 'notify', messages: [{ key: { remoteJid: '1203630@g.us' }, message: { conversation: 'STOP' } }] });
    a.sock.emit('messages.upsert', { type: 'append', messages: [{ key: { remoteJid: '15553333333@s.whatsapp.net' }, message: { conversation: 'STOP' } }] });
    expect(t.services.optout.isBlocked('+15552222222')).toBe(false);
    expect(t.services.optout.isBlocked('+15553333333')).toBe(false);
  });

  it('remove logs out and deletes the number', async () => {
    t = await makeTestApp();
    const a = await addOpenPoolNumber(t, '+447700900001');
    expect(await t.services.pool!.remove('+447700900001')).toBe(true);
    expect(a.sock.loggedOut).toBe(true);
    expect(t.services.pool!.health()).toEqual([]);
    expect(t.services.authStore.hasCreds('pool:+447700900001')).toBe(false);
  });

  it('returns queued with sendId when the pool is slower than SEND_SYNC_WAIT_MS', async () => {
    t = await makeTestApp({ env: { SEND_SYNC_WAIT_MS: '5' } });
    const { register, sendPayload } = await import('./helpers.js');
    const d = await register(t);
    t.services.entitlements.grant(d.deviceId, 'basic', 30);
    const { sock } = await addOpenPoolNumber(t, '+447700900001');
    sock.delayMs = 30;
    const r = (await t.app.inject({ method: 'POST', url: '/v1/send', headers: d.auth, payload: sendPayload() })).json();
    expect(r.results[0]).toMatchObject({ status: 'queued', route: 'pool' });
    await new Promise((res) => setTimeout(res, 150));
    const s = await t.app.inject({ method: 'GET', url: `/v1/sends/${r.results[0].sendId}`, headers: d.auth });
    expect(s.json()).toMatchObject({ status: 'sent', route: 'pool' });
  });
});
