import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { Writable } from 'node:stream';
import Database from 'better-sqlite3';
import pino from 'pino';
import { afterEach, describe, expect, it } from 'vitest';
import { loadConfig } from '../src/config.js';
import { isValidX25519Public, keyIdOf } from '../src/crypto.js';
import { migrate, openDb, SCHEMA_VERSION } from '../src/db.js';
import { loggerOptions } from '../src/logger.js';
import { addOpenPoolNumber, makeTestApp, register } from './helpers.js';
import { api, fakeEnvelope, fakeNtfy, fakeOtp, familyRowsFor, flush, keyPair, makeFamilyApp, verifiedUser, type FamilyApp } from './familyHelpers.js';

let f: FamilyApp;
afterEach(async () => {
  f?.services.pool?.stop();
  f?.services.userLinks?.stop();
  await f?.app.close();
});

const PHONE = '+447700900321';

describe('family verify/start', () => {
  it('sends a 6-digit code and stores only its HMAC and a masked number', async () => {
    f = await makeFamilyApp();
    const d = await register(f);
    const r = await api(f).start(d, PHONE, { locale: 'en-GB' });
    expect(r.statusCode).toBe(202);
    const body = r.json();
    expect(body).toEqual({ verificationId: expect.stringMatching(/^vrf_[A-Za-z0-9_-]{22}$/), expiresInSec: 600, resendAfterSec: 60, deliveredVia: 'whatsapp_cloud' });
    expect(f.otp.sent).toEqual([{ to: PHONE, code: expect.stringMatching(/^\d{6}$/), locale: 'en-GB' }]);
    const row = f.db.prepare('SELECT * FROM family_otps').get() as Record<string, unknown>;
    expect(row.code_hmac).not.toContain(f.otp.lastCode());
    expect(row.number_masked).toBe('+44•••••••321');
    expect(row.number_hmac).toMatch(/^[0-9a-f]{64}$/);
    // No plaintext number anywhere in the database.
    const dump = JSON.stringify(f.db.prepare('SELECT * FROM family_otps').all()) + JSON.stringify(f.db.prepare('SELECT * FROM family_otp_events').all());
    expect(dump).not.toContain('7700900321');
  });

  it('rejects channel "sms" (reserved) and bad numbers', async () => {
    f = await makeFamilyApp();
    const d = await register(f);
    expect((await api(f).start(d, PHONE, { channel: 'sms' })).json().error.code).toBe('invalid_request');
    expect((await api(f).start(d, '07700900321')).statusCode).toBe(400);
    expect(f.otp.sent).toHaveLength(0);
  });

  it('enforces the resend gap, and a new start replaces the old code', async () => {
    f = await makeFamilyApp();
    const d = await register(f);
    const a = api(f);
    const first = (await a.start(d, PHONE)).json().verificationId;
    const firstCode = f.otp.lastCode();
    const again = await a.start(d, PHONE);
    expect(again.statusCode).toBe(429);
    expect(again.json().error.code).toBe('rate_limited');
    expect(Number(again.headers['retry-after'])).toBeGreaterThan(0);
    f.clock.t += 61_000;
    const second = (await a.start(d, PHONE)).json().verificationId;
    expect(second).not.toBe(first);
    const old = await a.confirm(d, first, firstCode, keyPair().pubB64);
    expect(old.statusCode).toBe(404);
    expect((await a.confirm(d, second, f.otp.lastCode(), keyPair().pubB64)).statusCode).toBe(200);
  });

  it('throttles per number (3/hour, 6/day) across devices', async () => {
    f = await makeFamilyApp();
    const a = api(f);
    for (let i = 0; i < 3; i++) expect((await a.start(await register(f), PHONE)).statusCode).toBe(202);
    const blocked = await a.start(await register(f), PHONE);
    expect(blocked.statusCode).toBe(429);
    expect(Number(blocked.headers['retry-after'])).toBeGreaterThan(3000);
    f.clock.t += 3_600_001;
    for (let i = 0; i < 3; i++) expect((await a.start(await register(f), PHONE)).statusCode).toBe(202);
    f.clock.t += 3_600_001;
    expect((await a.start(await register(f), PHONE)).statusCode).toBe(429); // 6 today
    expect(f.otp.sent).toHaveLength(6);
  });

  it('throttles per device (5/day) and per IP', async () => {
    f = await makeFamilyApp();
    const d = await register(f);
    for (let i = 0; i < 5; i++) expect((await api(f).start(d, `+44770090000${i}`)).statusCode).toBe(202);
    expect((await api(f).start(d, '+447700900009')).statusCode).toBe(429);
    await f.app.close();

    f = await makeFamilyApp({ OTP_PER_IP_PER_HOUR: '2' });
    for (let i = 0; i < 2; i++) expect((await api(f).start(await register(f), `+44770090000${i}`)).statusCode).toBe(202);
    const ip = await api(f).start(await register(f), '+447700900005');
    expect(ip.statusCode).toBe(429);
    expect(ip.json().error.message).toMatch(/network/);
  });

  it('stops at the global daily cap with 503 delivery_unavailable', async () => {
    f = await makeFamilyApp({ OTP_GLOBAL_PER_DAY: '2' });
    for (let i = 0; i < 2; i++) expect((await api(f).start(await register(f), `+44770090000${i}`)).statusCode).toBe(202);
    const r = await api(f).start(await register(f), '+447700900005');
    expect(r.statusCode).toBe(503);
    expect(r.json().error.code).toBe('delivery_unavailable');
  });

  it('never sends to a number that replied STOP', async () => {
    f = await makeFamilyApp();
    f.services.optout.block(PHONE, 'pool');
    const r = await api(f).start(await register(f), PHONE);
    expect(r.statusCode).toBe(422);
    expect(r.json().error.code).toBe('delivery_blocked');
    expect(f.otp.sent).toHaveLength(0);
  });

  it('tries senders in order: transient falls through, not_on_whatsapp is final, none available is 503', async () => {
    const first = fakeOtp('whatsapp_cloud');
    const second = fakeOtp('whatsapp_pool');
    f = await makeFamilyApp({}, { otpSenders: [first.sender, second.sender] });
    first.state.outcome = { ok: false, error: 'transient' };
    const r = await api(f).start(await register(f), PHONE);
    expect(r.json().deliveredVia).toBe('whatsapp_pool');
    expect(second.sent).toHaveLength(1);

    first.state.outcome = { ok: false, error: 'not_on_whatsapp' };
    const n = await api(f).start(await register(f), '+447700900111');
    expect(n.statusCode).toBe(422);
    expect(n.json().error.code).toBe('not_on_whatsapp');
    expect(second.sent).toHaveLength(1);

    first.state.outcome = { ok: false, error: 'transient' };
    second.state.outcome = { ok: false, error: 'transient' };
    expect((await api(f).start(await register(f), '+447700900112')).statusCode).toBe(502);

    first.state.available = false;
    second.state.available = false;
    const none = await api(f).start(await register(f), '+447700900113');
    expect(none.statusCode).toBe(503);
    expect(f.db.prepare('SELECT COUNT(*) AS n FROM family_otps').get()).toEqual({ n: 1 });
  });

  it('real senders: Cloud authentication template first, pool text after a Cloud 5xx', async () => {
    const ntfy = fakeNtfy();
    const t = await makeTestApp({
      env: { WA_CLOUD_ENABLED: 'true', WA_CLOUD_TOKEN: 'x', WA_CLOUD_PHONE_NUMBER_ID: '1', WA_CLOUD_OTP_TEMPLATE_LANGS: 'en,de' },
      deps: { ntfy: ntfy.publisher },
    });
    f = t as unknown as FamilyApp;
    const d = await register(t);
    const r = await t.app.inject({ method: 'POST', url: '/v1/family/verify/start', headers: d.auth, payload: { phoneNumber: PHONE, locale: 'de-AT' } });
    expect(r.json().deliveredVia).toBe('whatsapp_cloud');
    const [url, init] = t.fetchImpl.mock.calls[0]! as [string, { body: string }];
    expect(url).toContain('/messages');
    const payload = JSON.parse(init.body);
    expect(payload.template.name).toBe('urgentring_verify');
    expect(payload.template.language.code).toBe('de');
    const code = payload.template.components[0].parameters[0].text;
    expect(code).toMatch(/^\d{6}$/);
    expect(payload.template.components[1]).toEqual({ type: 'button', sub_type: 'url', index: '0', parameters: [{ type: 'text', text: code }] });

    const { sock } = await addOpenPoolNumber(t, '+447700900001');
    t.fetchImpl.mockResolvedValueOnce({ ok: false, status: 500, json: async () => ({}) });
    const p = await t.app.inject({ method: 'POST', url: '/v1/family/verify/start', headers: (await register(t)).auth, payload: { phoneNumber: '+447700900555' } });
    expect(p.json().deliveredVia).toBe('whatsapp_pool');
    expect(sock.sent).toHaveLength(1);
    expect(sock.sent[0]!.jid).toBe('447700900555@s.whatsapp.net');
    expect(sock.sent[0]!.content.text).toMatch(/^Urgent Ring code: \d{6}\. It expires in 10 minutes\./);
    expect(sock.sent[0]!.content.location).toBeUndefined();
  });

  it('dev-log sender only outside production, and it logs the code without the number', async () => {
    expect(() => loadConfig({ ENCRYPTION_KEY: Buffer.alloc(32, 1).toString('base64'), NODE_ENV: 'production', OTP_DEV_LOG: 'true' })).toThrow(/OTP_DEV_LOG/);
    expect(() => loadConfig({ ENCRYPTION_KEY: Buffer.alloc(32, 1).toString('base64'), OTP_SENDERS: 'cloud,carrier-pigeon' })).toThrow(/OTP_SENDERS/);
    const lines: string[] = [];
    const log = pino(loggerOptions('debug'), new Writable({ write: (c, _e, cb) => (lines.push(String(c)), cb()) }));
    const t = await makeTestApp({ env: { OTP_DEV_LOG: 'true', OTP_SENDERS: '' }, deps: { log, ntfy: fakeNtfy().publisher } });
    f = t as unknown as FamilyApp;
    const r = await t.app.inject({ method: 'POST', url: '/v1/family/verify/start', headers: (await register(t)).auth, payload: { phoneNumber: PHONE } });
    expect(r.json().deliveredVia).toBe('dev_log');
    const line = lines.map((l) => JSON.parse(l)).find((l) => l.msg === 'DEV OTP');
    expect(line).toMatchObject({ verificationId: r.json().verificationId, devOtp: expect.stringMatching(/^\d{6}$/) });
    expect(lines.join('\n')).not.toContain('7700900321');
  });

  it('never writes the code or the number to the logs (non-dev senders)', async () => {
    const lines: string[] = [];
    const log = pino(loggerOptions('trace'), new Writable({ write: (c, _e, cb) => (lines.push(String(c)), cb()) }));
    const otp = fakeOtp();
    otp.state.outcome = { ok: false, error: 'transient' };
    const t = await makeTestApp({ env: { DEVICE_REGISTRATIONS_PER_IP_PER_HOUR: '100' }, deps: { log, ntfy: fakeNtfy().publisher, otpSenders: [otp.sender] } });
    f = t as unknown as FamilyApp;
    const d = await register(t);
    await t.app.inject({ method: 'POST', url: '/v1/family/verify/start', headers: d.auth, payload: { phoneNumber: PHONE } });
    otp.state.outcome = { ok: true };
    const d2 = await register(t);
    const s = await t.app.inject({ method: 'POST', url: '/v1/family/verify/start', headers: d2.auth, payload: { phoneNumber: '+447700900999' } });
    const code = otp.lastCode();
    await t.app.inject({ method: 'POST', url: '/v1/family/verify/confirm', headers: d2.auth, payload: { verificationId: s.json().verificationId, code: code === '000000' ? '000001' : '000000', publicKey: keyPair().pubB64 } });
    log.info({ code, phoneNumber: PHONE, numbers: [PHONE], envelope: 'x', topic: 'fam_x' }, 'probe');
    const all = lines.join('\n');
    expect(lines.length).toBeGreaterThan(0);
    expect(all).not.toContain(code);
    expect(all).not.toContain('7700900321');
    expect(all).not.toContain('fam_x');
  });
});

describe('family verify/confirm', () => {
  it('5 wrong codes lock the code; expiry; the server computes the key id', async () => {
    f = await makeFamilyApp();
    const a = api(f);
    const d = await register(f);
    const id = (await a.start(d, PHONE)).json().verificationId;
    const code = f.otp.lastCode();
    const wrong = code === '123456' ? '654321' : '123456';
    const kp = keyPair();
    for (let i = 1; i <= 4; i++) {
      const r = await a.confirm(d, id, wrong, kp.pubB64);
      expect(r.statusCode).toBe(422);
      expect(r.json().error).toMatchObject({ code: 'otp_invalid', attemptsLeft: 5 - i });
    }
    const fifth = await a.confirm(d, id, wrong, kp.pubB64);
    expect(fifth.statusCode).toBe(429);
    expect(fifth.json().error.code).toBe('otp_locked');
    expect((await a.confirm(d, id, code, kp.pubB64)).json().error.code).toBe('otp_locked');

    // Expiry
    f.clock.t += 61_000;
    const id2 = (await a.start(d, PHONE)).json().verificationId;
    const code2 = f.otp.lastCode();
    f.clock.t += 600_001;
    expect((await a.confirm(d, id2, code2, kp.pubB64)).json().error.code).toBe('otp_expired');

    f.clock.t += 61_000;
    const id3 = (await a.start(d, PHONE)).json().verificationId;
    const ok = await a.confirm(d, id3, f.otp.lastCode(), kp.pubB64);
    expect(ok.statusCode).toBe(200);
    const me = ok.json();
    expect(me).toEqual({
      verified: true,
      moved: false,
      numberMasked: '+44•••••••321',
      keyId: keyIdOf(kp.pub),
      inbox: { server: 'https://ntfy.sh', topic: expect.stringMatching(/^fam_[A-Za-z0-9_-]{22}$/) },
      verifiedAt: new Date(f.clock.t).toISOString(),
      inboxAlerts: true,
      pendingIncomingRequests: 0,
    });
    // Single use
    expect((await a.confirm(d, id3, f.otp.lastCode(), keyPair().pubB64)).statusCode).toBe(404);
    // The topic is sealed at rest.
    const row = f.db.prepare('SELECT * FROM family_identities').get() as { topic_ct: Buffer };
    expect(row.topic_ct.toString('utf8')).not.toContain(me.inbox.topic);
    expect((await a.me(d)).json()).toEqual(me);
  });

  it('a verification id belongs to the device that started it', async () => {
    f = await makeFamilyApp();
    const id = (await api(f).start(await register(f), PHONE)).json().verificationId;
    expect((await api(f).confirm(await register(f), id, f.otp.lastCode(), keyPair().pubB64)).statusCode).toBe(404);
  });

  it('rejects bad and small-order public keys without using up an attempt', async () => {
    expect(isValidX25519Public(Buffer.alloc(32))).toBe(false);
    expect(isValidX25519Public(Buffer.from('e0eb7a7c3b41b8ae1656e3faf19fc46ada098deb9c32b1fd866205165f49b800', 'hex'))).toBe(false);
    expect(isValidX25519Public(Buffer.from('e0eb7a7c3b41b8ae1656e3faf19fc46ada098deb9c32b1fd866205165f49b880', 'hex'))).toBe(false);
    expect(isValidX25519Public(keyPair().pub)).toBe(true);
    f = await makeFamilyApp();
    const d = await register(f);
    const id = (await api(f).start(d, PHONE)).json().verificationId;
    const code = f.otp.lastCode();
    const small = Buffer.from('0100000000000000000000000000000000000000000000000000000000000000', 'hex').toString('base64url');
    for (const k of [Buffer.alloc(32).toString('base64url'), small, Buffer.alloc(31, 9).toString('base64url'), 'not-a-key']) {
      const r = await api(f).confirm(d, id, code, k);
      expect(r.statusCode).toBe(400);
    }
    expect((f.db.prepare('SELECT attempts FROM family_otps').get() as { attempts: number }).attempts).toBe(0);
    expect((await api(f).confirm(d, id, code, keyPair().pubB64)).statusCode).toBe(200);
  });

  it('a public key registered to another device is a 409 conflict', async () => {
    f = await makeFamilyApp();
    const a = await verifiedUser(f, PHONE);
    const d = await register(f);
    const id = (await api(f).start(d, '+447700900999')).json().verificationId;
    const r = await api(f).confirm(d, id, f.otp.lastCode(), a.pubB64);
    expect(r.statusCode).toBe(409);
    expect(r.json().error.code).toBe('conflict');
  });

  it('re-verifying the number on a new install transfers it: old key and topic gone, requests cancelled, moved tombstone', async () => {
    f = await makeFamilyApp();
    const oldA = await verifiedUser(f, PHONE);
    const oldTopic = (await api(f).me(oldA)).json().inbox.topic;
    const b = await verifiedUser(f, '+15551234567');
    // A pending request from B to old A, and one from old A to B.
    expect((await api(f).request(b, oldA.keyId, fakeEnvelope(b.keyId, oldA.keyId))).statusCode).toBe(202);
    expect((await api(f).request(oldA, b.keyId, fakeEnvelope(oldA.keyId, b.keyId))).statusCode).toBe(202);
    await flush();
    f.ntfy.posts.length = 0;

    const newA = await verifiedUser(f, PHONE);
    await flush();
    expect((await api(f).me(oldA)).json()).toEqual({ verified: false, moved: true });
    expect(f.ntfy.posts).toContainEqual({ server: 'https://ntfy.sh', topic: oldTopic, body: { v: 2, type: 'sys', event: 'number_moved' } });
    // B looks up A and gets the new key; the old key is gone.
    const found = (await api(f).lookup(b, [PHONE])).json().results[0];
    expect(found.keyId).toBe(newA.keyId);
    const stale = await api(f).relay(b, oldA.keyId, fakeEnvelope(b.keyId, oldA.keyId));
    expect(stale.statusCode).toBe(409);
    expect(stale.json().error).toMatchObject({ code: 'key_mismatch', which: 'recipient' });
    const states = f.db.prepare('SELECT state FROM family_requests ORDER BY created_at').all() as { state: string }[];
    expect(states.map((s) => s.state)).toEqual(['cancelled', 'cancelled']);
    expect((await api(f).list(b, 'out')).json().requests[0].state).toBe('cancelled');
    // Verifying again on the old install takes the number back.
    await verifiedUser(f, PHONE, oldA);
    expect((await api(f).me(oldA)).json().verified).toBe(true);
    expect((await api(f).me(newA)).json()).toEqual({ verified: false, moved: true });
  });

  it('re-verifying with another number replaces the identity', async () => {
    f = await makeFamilyApp();
    const a = await verifiedUser(f, PHONE);
    const b = await verifiedUser(f, '+15551234567');
    await verifiedUser(f, '+447700900999', a, keyPair());
    const r = (await api(f).lookup(b, [PHONE, '+447700900999'])).json().results;
    expect(r[0]).toEqual({ number: PHONE, found: false });
    expect(r[1].found).toBe(true);
    expect(f.db.prepare('SELECT COUNT(*) AS n FROM family_identities').get()).toEqual({ n: 2 });
    expect((await api(f).me(a)).json().moved).toBe(false);
  });

  it('rotates the key and the inbox, 3 a day each', async () => {
    f = await makeFamilyApp();
    const a = await verifiedUser(f, PHONE);
    const before = (await api(f).me(a)).json();
    for (let i = 0; i < 3; i++) {
      const kp = keyPair();
      const r = await f.app.inject({ method: 'POST', url: '/v1/family/key', headers: a.auth, payload: { publicKey: kp.pubB64 } });
      expect(r.json()).toEqual({ keyId: kp.keyId });
    }
    const fourth = await f.app.inject({ method: 'POST', url: '/v1/family/key', headers: a.auth, payload: { publicKey: keyPair().pubB64 } });
    expect(fourth.statusCode).toBe(429);
    const inbox = await f.app.inject({ method: 'POST', url: '/v1/family/inbox/rotate', headers: a.auth });
    expect(inbox.json().inbox.topic).not.toBe(before.inbox.topic);
    expect((await api(f).me(a)).json().inbox).toEqual(inbox.json().inbox);
    expect(f.db.prepare('SELECT key_epoch FROM family_identities').get()).toEqual({ key_epoch: 4 });
  });
});

describe('family deletion, features, migration', () => {
  it('DELETE /v1/family/me removes every family row for the device and keeps the device', async () => {
    f = await makeFamilyApp();
    const a = await verifiedUser(f, PHONE);
    const b = await verifiedUser(f, '+15551234567');
    await api(f).lookup(a, ['+15551234567', '+15550000000']);
    await api(f).relay(a, b.keyId, fakeEnvelope(a.keyId, b.keyId));
    await api(f).relay(b, a.keyId, fakeEnvelope(b.keyId, a.keyId));
    await api(f).request(b, a.keyId, fakeEnvelope(b.keyId, a.keyId));
    await api(f).block(a, '+15559999999');
    f.clock.t += 61_000;
    await api(f).start(a, '+447700900999'); // an open OTP row
    expect(familyRows(a.deviceId)).toEqual({ identities: 1, otps: 2, requests: 1, blocks: 1, lookups: 3, relays: 3, idempotency: 1, moved: 0 });

    expect((await api(f).deleteMe(a)).statusCode).toBe(204);
    expect(familyRows(a.deviceId)).toEqual({ identities: 0, otps: 0, requests: 0, blocks: 0, lookups: 0, relays: 0, idempotency: 0, moved: 0 });
    expect((await api(f).me(a)).json()).toEqual({ verified: false, moved: false });
    expect((await f.app.inject({ method: 'GET', url: '/v1/me', headers: a.auth })).statusCode).toBe(200);
    // B can no longer find A.
    expect((await api(f).lookup(b, [PHONE])).json().results[0].found).toBe(false);
  });

  it('DELETE /v1/devices/me removes every family row too', async () => {
    f = await makeFamilyApp();
    const a = await verifiedUser(f, PHONE);
    const b = await verifiedUser(f, '+15551234567');
    await api(f).relay(a, b.keyId, fakeEnvelope(a.keyId, b.keyId));
    await api(f).request(a, b.keyId, fakeEnvelope(a.keyId, b.keyId));
    await api(f).block(a, '+15559999999');
    expect((await f.app.inject({ method: 'DELETE', url: '/v1/devices/me', headers: a.auth })).statusCode).toBe(204);
    expect(familyRows(a.deviceId)).toEqual({ identities: 0, otps: 0, requests: 0, blocks: 0, lookups: 0, relays: 0, idempotency: 0, moved: 0 });
    expect((await api(f).lookup(b, [PHONE])).json().results[0].found).toBe(false);
  });

  it('reports familyV2 and, when off, refuses everything except GET/DELETE /family/me', async () => {
    f = await makeFamilyApp();
    const d = await register(f);
    expect((await f.app.inject({ method: 'GET', url: '/v1/features' })).json().features.familyV2).toBe(true);
    expect((await f.app.inject({ method: 'GET', url: '/v1/me', headers: d.auth })).json().features.familyV2).toBe(true);
    await f.app.close();

    f = await makeFamilyApp({ FEATURE_FAMILY_V2: 'false' });
    const e = await register(f);
    expect((await f.app.inject({ method: 'GET', url: '/v1/features' })).json().features.familyV2).toBe(false);
    for (const r of [
      await api(f).start(e, PHONE),
      await api(f).lookup(e, [PHONE]),
      await api(f).relay(e, 'A'.repeat(22), 'AA'),
      await api(f).list(e),
      await api(f).blocks(e),
    ]) {
      expect(r.statusCode).toBe(403);
      expect(r.json().error).toMatchObject({ code: 'feature_disabled', feature: 'familyV2' });
    }
    expect((await api(f).me(e)).statusCode).toBe(200);
    expect((await api(f).deleteMe(e)).statusCode).toBe(204);
  });

  it('unauthenticated and unverified callers are refused', async () => {
    f = await makeFamilyApp();
    expect((await f.app.inject({ method: 'GET', url: '/v1/family/me' })).statusCode).toBe(401);
    const d = await register(f);
    for (const r of [await api(f).lookup(d, [PHONE]), await api(f).relay(d, 'A'.repeat(22), 'AA'), await api(f).list(d)]) {
      expect(r.statusCode).toBe(403);
      expect(r.json().error.code).toBe('not_verified');
    }
  });

  it('maintenance prunes the logs on schedule and drops identities idle for FAMILY_IDLE_DAYS', async () => {
    f = await makeFamilyApp({ FAMILY_IDLE_DAYS: '10' });
    const a = await verifiedUser(f, PHONE);
    const b = await verifiedUser(f, '+15551234567');
    await api(f).lookup(a, ['+15551234567']);
    await api(f).relay(a, b.keyId, fakeEnvelope(a.keyId, b.keyId));
    const count = (table: string) => (f.db.prepare(`SELECT COUNT(*) AS n FROM ${table}`).get() as { n: number }).n;
    f.clock.t += 86_400_000 + 600_001;
    f.services.family.prune();
    expect(count('family_otps')).toBe(0);
    expect(count('family_otp_events')).toBe(0);
    expect(count('family_idempotency')).toBe(0);
    expect(count('family_lookup_log')).toBe(2);
    f.clock.t += 86_400_000;
    f.services.family.prune();
    expect(count('family_lookup_log')).toBe(0);
    expect(count('family_relay_log')).toBe(1);
    f.clock.t += 5 * 86_400_000;
    f.services.family.prune();
    expect(count('family_relay_log')).toBe(0);
    expect(count('family_identities')).toBe(2);
    await api(f).me(b); // b stays active
    f.clock.t += 4 * 86_400_000;
    f.services.family.prune();
    expect(f.db.prepare('SELECT device_id FROM family_identities').all()).toEqual([{ device_id: b.deviceId }]);
  });

  it('a v2 database upgrades to v3 and keeps its data', () => {
    const dir = mkdtempSync(join(tmpdir(), 'urdb-'));
    try {
      const file = join(dir, 'db.sqlite');
      const old = new Database(file);
      migrate(old, 2);
      old.prepare("INSERT INTO devices (id, token_hash, created_at, last_seen_at) VALUES ('dev-1', 'h', 1, 2)").run();
      old.prepare("INSERT INTO send_log (device_id, channel, status, ts, subject) VALUES ('dev-1', 'whatsapp', 'sent', 3, 'dev:dev-1')").run();
      expect(old.pragma('user_version', { simple: true })).toBe(2);
      old.close();
      const db = openDb(file);
      expect(db.pragma('user_version', { simple: true })).toBe(SCHEMA_VERSION);
      expect(SCHEMA_VERSION).toBe(3);
      expect(db.prepare('SELECT id FROM devices').all()).toEqual([{ id: 'dev-1' }]);
      expect(db.prepare('SELECT COUNT(*) AS n FROM send_log').get()).toEqual({ n: 1 });
      expect(db.prepare('SELECT COUNT(*) AS n FROM family_identities').get()).toEqual({ n: 0 });
      db.close();
    } finally {
      rmSync(dir, { recursive: true, force: true });
    }
  });
});

const familyRows = (deviceId: string) => familyRowsFor(f, deviceId);
