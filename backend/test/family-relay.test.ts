import pino from 'pino';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { testConfig } from '../src/config.js';
import { HttpNtfyPublisher, parseEnvelope } from '../src/services/family/relay.js';
import { register } from './helpers.js';
import { api, fakeEnvelope, keyPair, makeFamilyApp, open, seal, verifiedUser, type FamilyApp, type Verified } from './familyHelpers.js';

let f: FamilyApp;
afterEach(async () => {
  f?.services.pool?.stop();
  f?.services.userLinks?.stop();
  await f?.app.close();
});

const A = '+447700900321';
const B = '+15551234567';
const C = '+33612345678';

describe('family lookup (contact discovery)', () => {
  it('returns only a public key, its id and caps; unknown, own and blocked-by numbers look the same', async () => {
    f = await makeFamilyApp();
    const a = await verifiedUser(f, A);
    const b = await verifiedUser(f, B);
    const c = await verifiedUser(f, C);
    expect((await api(f).block(c, A)).statusCode).toBe(204);
    const r = await api(f).lookup(a, [B, '+15550000000', A, C]);
    expect(r.statusCode).toBe(200);
    expect(r.json()).toEqual({
      results: [
        { number: B, found: true, keyId: b.keyId, publicKey: b.pubB64, caps: ['inbox_v2'] },
        { number: '+15550000000', found: false },
        { number: A, found: false },
        { number: C, found: false },
      ],
    });
    // Only the rate-limit rows are stored, as HMACs.
    const rows = f.db.prepare('SELECT * FROM family_lookup_log').all() as { target_hmac: string | null }[];
    expect(rows).toHaveLength(5); // 1 call + 4 distinct targets
    expect(JSON.stringify(rows)).not.toContain('5551234567');
    expect(rows.filter((x) => x.target_hmac).every((x) => /^[0-9a-f]{64}$/.test(x.target_hmac!))).toBe(true);
  });

  it('validates input: 1 to 20 unique E.164 numbers', async () => {
    f = await makeFamilyApp();
    const a = await verifiedUser(f, A);
    const many = Array.from({ length: 21 }, (_, i) => `+1555000${String(i).padStart(4, '0')}`);
    expect((await api(f).lookup(a, many)).statusCode).toBe(400);
    expect((await api(f).lookup(a, [])).statusCode).toBe(400);
    expect((await api(f).lookup(a, [B, B])).statusCode).toBe(400);
    expect((await api(f).lookup(a, ['12345'])).statusCode).toBe(400);
  });

  it('caps calls per hour and distinct numbers per day; repeats are free', async () => {
    f = await makeFamilyApp({ FAMILY_LOOKUP_PER_HOUR: '3', FAMILY_LOOKUP_DISTINCT_PER_DAY: '3' });
    const a = await verifiedUser(f, A);
    expect((await api(f).lookup(a, ['+15550000001', '+15550000002', '+15550000003'])).statusCode).toBe(200);
    expect((await api(f).lookup(a, ['+15550000001'])).statusCode).toBe(200); // already counted
    const over = await api(f).lookup(a, ['+15550000004']);
    expect(over.statusCode).toBe(429);
    expect(over.json().error.message).toMatch(/different numbers/);
    f.clock.t += 86_400_001;
    expect((await api(f).lookup(a, ['+15550000004'])).statusCode).toBe(200);
    expect((await api(f).lookup(a, ['+15550000004'])).statusCode).toBe(200);
    expect((await api(f).lookup(a, ['+15550000004'])).statusCode).toBe(200);
    const calls = await api(f).lookup(a, ['+15550000004']);
    expect(calls.statusCode).toBe(429);
    expect(calls.json().error.message).toMatch(/this hour/);
  });

  it('a lookup of someone who just messaged you is free', async () => {
    f = await makeFamilyApp({ FAMILY_LOOKUP_DISTINCT_PER_DAY: '1' });
    const a = await verifiedUser(f, A);
    const b = await verifiedUser(f, B);
    expect((await api(f).relay(b, a.keyId, fakeEnvelope(b.keyId, a.keyId))).statusCode).toBe(202);
    expect((await api(f).lookup(a, [B])).json().results[0].found).toBe(true);
    expect((await api(f).lookup(a, ['+15550000001'])).statusCode).toBe(200); // the 1 counted number
    expect((await api(f).lookup(a, ['+15550000002'])).statusCode).toBe(429);
    expect((await api(f).lookup(a, [B])).statusCode).toBe(200); // still free
  });

  it('sender check: free, bound to a real message, and only says whether the number is the sender', async () => {
    f = await makeFamilyApp({ FAMILY_LOOKUP_DISTINCT_PER_DAY: '1', FAMILY_LOOKUP_PER_HOUR: '1', FAMILY_SENDER_CHECKS_PER_HOUR: '5' });
    const a = await verifiedUser(f, A);
    const b = await verifiedUser(f, B);
    const c = await verifiedUser(f, C);
    const check = (d: Verified, number: string, senderKeyId: string) =>
      f.app.inject({ method: 'POST', url: '/v1/family/lookup', headers: d.auth, payload: { numbers: [number], senderKeyId } });
    expect((await api(f).relay(b, a.keyId, fakeEnvelope(b.keyId, a.keyId))).statusCode).toBe(202);
    // B messaged A, then claims to be C in the ciphertext: A learns "not the sender", for free.
    for (let i = 0; i < 3; i++) {
      expect((await check(a, `+1555000000${i}`, b.keyId)).json().results).toEqual([{ number: `+1555000000${i}`, found: false }]);
    }
    expect((await check(a, C, b.keyId)).json().results).toEqual([{ number: C, found: false }]);
    expect((await check(a, B, b.keyId)).json().results).toEqual([{ number: B, found: true, keyId: b.keyId, publicKey: b.pubB64, caps: ['inbox_v2'] }]);
    // None of that was counted: A's one real lookup still works.
    expect(f.db.prepare('SELECT COUNT(*) AS n FROM family_lookup_log').get()).toEqual({ n: 0 });
    expect((await api(f).lookup(a, [C])).json().results[0].found).toBe(true);
    // Its own hourly cap.
    expect((await check(a, B, b.keyId)).statusCode).toBe(429);
    // A key that never messaged you is an ordinary (counted) lookup; one number only.
    expect((await check(b, C, c.keyId)).json().results[0]).toMatchObject({ number: C, found: true });
    expect((await check(b, '+15550000009', c.keyId)).statusCode).toBe(429);
    const two = await f.app.inject({ method: 'POST', url: '/v1/family/lookup', headers: a.auth, payload: { numbers: [B, C], senderKeyId: b.keyId } });
    expect(two.statusCode).toBe(400);
  });

  it('per-IP limit', async () => {
    f = await makeFamilyApp({ FAMILY_LOOKUP_PER_IP_PER_HOUR: '2' });
    const a = await verifiedUser(f, A);
    const b = await verifiedUser(f, B);
    expect((await api(f).lookup(a, [C])).statusCode).toBe(200);
    expect((await api(f).lookup(b, [C])).statusCode).toBe(200);
    expect((await api(f).lookup(a, [C])).statusCode).toBe(429);
  });
});

describe('HttpNtfyPublisher', () => {
  const log = pino({ level: 'silent' });
  it('posts text with Cache and auth headers, retries once on 5xx or network errors, not on 4xx', async () => {
    const calls: { url: string; headers: Record<string, string> }[] = [];
    const answers: (number | Error)[] = [503, 200, 400, new Error('net'), new Error('net')];
    const fetchImpl = vi.fn(async (url: string, init: { headers: Record<string, string> }) => {
      calls.push({ url, headers: init.headers });
      const a = answers.shift()!;
      if (a instanceof Error) throw a;
      return { ok: a < 300, status: a };
    });
    const cfg = testConfig({ FAMILY_NTFY_TOKEN: 'tok', FAMILY_NTFY_RETRY_MS: '1' });
    const p = new HttpNtfyPublisher(cfg, fetchImpl, log);
    expect(await p.publish('https://ntfy.sh', 'fam_x', '{}')).toBe(true);
    expect(calls).toHaveLength(2);
    expect(calls[0]).toEqual({
      url: 'https://ntfy.sh/fam_x',
      headers: { 'Content-Type': 'text/plain', Cache: 'yes', Authorization: 'Bearer tok', Firebase: 'no' },
    });
    expect(await p.publish('https://ntfy.example.com', 'fam_y', '{}')).toBe(false); // 400: no retry
    expect(calls).toHaveLength(3);
    expect(calls[2]!.headers.Firebase).toBeUndefined();
    expect(await p.publish('https://ntfy.example.com', 'fam_y', '{}')).toBe(false); // two network errors
    expect(calls).toHaveLength(5);
  });

  it('times out a hanging publish', async () => {
    const cfg = testConfig({ FAMILY_NTFY_TIMEOUT_MS: '100', FAMILY_NTFY_RETRY_MS: '1' });
    const p = new HttpNtfyPublisher(cfg, () => new Promise(() => undefined), log);
    expect(await p.publish('https://ntfy.example.com', 'fam_z', '{}')).toBe(false);
  });
});

describe('family envelope header', () => {
  it('parses the fixed header and enforces version, suite, size and encoding', () => {
    const s = keyPair();
    const r = keyPair();
    const env = fakeEnvelope(s.keyId, r.keyId);
    expect(parseEnvelope(env).header).toEqual({ version: 2, suite: 1, senderKeyId: s.keyId, recipientKeyId: r.keyId });
    const code = (e: unknown) => {
      try {
        parseEnvelope(e);
        return 'ok';
      } catch (err) {
        return (err as { code: string }).code;
      }
    };
    expect(code(fakeEnvelope(s.keyId, r.keyId, 256, 3))).toBe('envelope_invalid');
    expect(code(fakeEnvelope(s.keyId, r.keyId, 256, 2, 2))).toBe('envelope_invalid');
    expect(code(fakeEnvelope(s.keyId, r.keyId, 15))).toBe('envelope_invalid'); // shorter than the tag
    expect(code(fakeEnvelope(s.keyId, r.keyId, 16))).toBe('ok');
    expect(code(fakeEnvelope(s.keyId, r.keyId, 1500))).toBe('envelope_invalid'); // > 2048 chars
    expect(code(env + '=')).toBe('envelope_invalid');
    expect(code(env.replace(/^./, '+'))).toBe('envelope_invalid');
    expect(code(undefined)).toBe('envelope_invalid');
  });
});

describe('family relay', () => {
  it('end to end: the recipient opens what the server relayed, with the sender key the server attached', async () => {
    f = await makeFamilyApp();
    const a = await verifiedUser(f, A);
    const b = await verifiedUser(f, B);
    const plaintext = Buffer.from(JSON.stringify({ v: 2, kind: 'loc', from: A, to: B, loc: { lat: 51.5, lng: -0.12 } }).padEnd(256, ' '));
    const env = seal(a, b.pub, plaintext);
    const r = await api(f).relay(a, b.keyId, env, 'idem-0001');
    expect(r.statusCode).toBe(202);
    expect(r.json()).toEqual({ id: expect.stringMatching(/^rly_/) });
    const topic = (await api(f).me(b)).json().inbox.topic;
    expect(f.ntfy.posts).toHaveLength(1);
    const post = f.ntfy.posts[0]!;
    expect(post).toMatchObject({ server: 'https://ntfy.sh', topic, body: { v: 2, type: 'env', id: r.json().id, ts: f.clock.t, spk: a.pubB64, env } });
    expect(open(b, Buffer.from(post.body.spk, 'base64url'), post.body.env).equals(plaintext)).toBe(true);
    // The server stored nothing of the envelope.
    expect(JSON.stringify(f.db.prepare('SELECT * FROM family_relay_log').all())).not.toContain(env.slice(0, 40));
  });

  it('checks the sender and recipient key ids', async () => {
    f = await makeFamilyApp();
    const a = await verifiedUser(f, A);
    const b = await verifiedUser(f, B);
    const c = await verifiedUser(f, C);
    const sender = await api(f).relay(a, b.keyId, fakeEnvelope(c.keyId, b.keyId));
    expect(sender.statusCode).toBe(409);
    expect(sender.json().error).toMatchObject({ code: 'key_mismatch', which: 'sender' });
    const mismatch = await api(f).relay(a, b.keyId, fakeEnvelope(a.keyId, c.keyId));
    expect(mismatch.json().error).toMatchObject({ code: 'key_mismatch', which: 'recipient' });
    const unknown = await api(f).relay(a, keyPair().keyId, fakeEnvelope(a.keyId, keyPair().keyId));
    expect(unknown.json().error).toMatchObject({ code: 'key_mismatch', which: 'recipient' });
    // After B rotates, the old key id gets the same answer as a never-seen one.
    const oldB = b.keyId;
    const kp = keyPair();
    await f.app.inject({ method: 'POST', url: '/v1/family/key', headers: b.auth, payload: { publicKey: kp.pubB64 } });
    const stale = await api(f).relay(a, oldB, fakeEnvelope(a.keyId, oldB));
    expect(stale.statusCode).toBe(409);
    expect(stale.json()).toEqual(unknown.json());
    expect((await api(f).relay(a, kp.keyId, fakeEnvelope(a.keyId, kp.keyId))).statusCode).toBe(202);
    expect((await api(f).relay(a, a.keyId, fakeEnvelope(a.keyId, a.keyId))).statusCode).toBe(400);
    expect(f.ntfy.posts).toHaveLength(1);
  });

  it('a blocked sender gets 202 and nothing is posted', async () => {
    f = await makeFamilyApp();
    const a = await verifiedUser(f, A);
    const b = await verifiedUser(f, B);
    await api(f).block(b, A);
    expect((await api(f).blocks(b)).json()).toEqual({ count: 1 });
    const r = await api(f).relay(a, b.keyId, fakeEnvelope(a.keyId, b.keyId));
    expect(r.statusCode).toBe(202);
    expect(r.json().id).toMatch(/^rly_/);
    expect(f.ntfy.posts).toHaveLength(0);
    await api(f).unblock(b, A);
    expect((await api(f).blocks(b)).json()).toEqual({ count: 0 });
    expect((await api(f).relay(a, b.keyId, fakeEnvelope(a.keyId, b.keyId))).statusCode).toBe(202);
    expect(f.ntfy.posts).toHaveLength(1);
  });

  it('per-pair, per-sender and inbound limits', async () => {
    f = await makeFamilyApp({ FAMILY_RELAY_PER_PAIR_PER_HOUR: '2', FAMILY_RELAY_PER_HOUR: '3', FAMILY_INBOUND_PER_HOUR: '4' });
    const a = await verifiedUser(f, A);
    const b = await verifiedUser(f, B);
    const c = await verifiedUser(f, C);
    const d = await verifiedUser(f, '+33612345679');
    const send = (from: typeof a, to: typeof a) => api(f).relay(from, to.keyId, fakeEnvelope(from.keyId, to.keyId));
    expect((await send(a, b)).statusCode).toBe(202);
    expect((await send(a, b)).statusCode).toBe(202);
    const pair = await send(a, b);
    expect(pair.statusCode).toBe(429);
    expect(pair.json().error.message).toMatch(/this person/);
    expect((await send(a, c)).statusCode).toBe(202);
    const sender = await send(a, d);
    expect(sender.statusCode).toBe(429);
    expect(sender.json().error.message).toMatch(/sent this hour/);
    // b's inbox already has 2 from a; 2 more from c and d fill it.
    expect((await send(c, b)).statusCode).toBe(202);
    expect((await send(d, b)).statusCode).toBe(202);
    const inbound = await send(d, b);
    expect(inbound.statusCode).toBe(429);
    expect(inbound.json().error.message).toMatch(/receiving too many/);
    f.clock.t += 3_600_001;
    expect((await send(a, b)).statusCode).toBe(202);
  });

  it('replays the stored response for the same idempotency key and posts once', async () => {
    f = await makeFamilyApp();
    const a = await verifiedUser(f, A);
    const b = await verifiedUser(f, B);
    const env = fakeEnvelope(a.keyId, b.keyId);
    const [r1, r2] = await Promise.all([api(f).relay(a, b.keyId, env, 'same-key-1'), api(f).relay(a, b.keyId, env, 'same-key-1')]);
    const r3 = await api(f).relay(a, b.keyId, env, 'same-key-1');
    expect(r1.json()).toEqual(r2.json());
    expect(r3.json()).toEqual(r1.json());
    expect(f.ntfy.posts).toHaveLength(1);
  });

  it('an ntfy failure is 502 with no idempotency row; the retry posts once', async () => {
    f = await makeFamilyApp();
    const a = await verifiedUser(f, A);
    const b = await verifiedUser(f, B);
    const env = fakeEnvelope(a.keyId, b.keyId);
    f.ntfy.state.ok = false;
    const r = await api(f).relay(a, b.keyId, env, 'retry-key-1');
    expect(r.statusCode).toBe(502);
    expect(r.json().error.code).toBe('upstream_error');
    expect(f.db.prepare('SELECT COUNT(*) AS n FROM family_idempotency').get()).toEqual({ n: 0 });
    f.ntfy.state.ok = true;
    const ok = await api(f).relay(a, b.keyId, env, 'retry-key-1');
    expect(ok.statusCode).toBe(202);
    expect((await api(f).relay(a, b.keyId, env, 'retry-key-1')).json()).toEqual(ok.json());
    expect(f.ntfy.posts).toHaveLength(1);
  });

  it('size limits: envelope over 2048 characters, body over 8 KB, bad idempotency key', async () => {
    f = await makeFamilyApp();
    const a = await verifiedUser(f, A);
    const b = await verifiedUser(f, B);
    const big = await api(f).relay(a, b.keyId, fakeEnvelope(a.keyId, b.keyId, 1500));
    expect(big.statusCode).toBe(400);
    expect(big.json().error.code).toBe('envelope_invalid');
    const huge = await f.app.inject({ method: 'POST', url: '/v1/family/relay', headers: a.auth, payload: { to: b.keyId, envelope: 'A'.repeat(9000), idempotencyKey: 'abcdefgh' } });
    expect(huge.statusCode).toBe(413);
    expect((await api(f).relay(a, b.keyId, fakeEnvelope(a.keyId, b.keyId), 'short')).statusCode).toBe(400);
    expect(f.ntfy.posts).toHaveLength(0);
  });

  it('unverified senders are refused', async () => {
    f = await makeFamilyApp();
    const b = await verifiedUser(f, B);
    const d = await register(f);
    const r = await api(f).relay(d, b.keyId, fakeEnvelope(keyPair().keyId, b.keyId));
    expect(r.statusCode).toBe(403);
    expect(r.json().error.code).toBe('not_verified');
  });
});
