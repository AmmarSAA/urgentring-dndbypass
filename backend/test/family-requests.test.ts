import { afterEach, describe, expect, it } from 'vitest';
import { api, fakeEnvelope, flush, keyPair, makeFamilyApp, verifiedUser, type FamilyApp, type Verified } from './familyHelpers.js';

let f: FamilyApp;
afterEach(async () => {
  f?.services.pool?.stop();
  f?.services.userLinks?.stop();
  await f?.app.close();
});

const A = '+447700900321';
const B = '+15551234567';
const DAY = 86_400_000;

const ask = (from: Verified, to: Verified) => api(f).request(from, to.keyId, fakeEnvelope(from.keyId, to.keyId));
const inbox = async (u: Verified) => (await api(f).me(u)).json().inbox.topic as string;
const postsTo = async (u: Verified) => {
  const topic = await inbox(u);
  return f.ntfy.posts.filter((p) => p.topic === topic).map((p) => p.body);
};

describe('family add-requests', () => {
  it('create, list both ways, accept relays the answer to the requester', async () => {
    f = await makeFamilyApp();
    const a = await verifiedUser(f, A);
    const b = await verifiedUser(f, B);
    const env = fakeEnvelope(b.keyId, a.keyId);
    const r = await api(f).request(b, a.keyId, env);
    expect(r.statusCode).toBe(202);
    const { requestId, expiresAt } = r.json();
    expect(requestId).toMatch(/^req_[A-Za-z0-9_-]{16}$/);
    expect(expiresAt).toBe(new Date(f.clock.t + 7 * DAY).toISOString());
    await flush();
    const toA = await postsTo(a);
    expect(toA).toEqual([
      { v: 2, type: 'env', id: requestId, ts: f.clock.t, spk: b.pubB64, env, rq: requestId },
      { v: 2, type: 'sys', event: 'requests_changed' },
    ]);
    expect((await api(f).me(a)).json().pendingIncomingRequests).toBe(1);

    const incoming = (await api(f).list(a, 'in')).json().requests;
    expect(incoming).toEqual([
      { requestId, dir: 'in', state: 'pending', peerKeyId: b.keyId, createdAt: expect.any(String), expiresAt, envelope: env, senderPublicKey: b.pubB64 },
    ]);
    expect((await api(f).list(b, 'out')).json().requests).toEqual([
      { requestId, dir: 'out', state: 'pending', peerKeyId: a.keyId, createdAt: expect.any(String), expiresAt },
    ]);
    expect((await api(f).list(b)).json().requests).toHaveLength(1);

    // Accept needs an addresp envelope from A to B's current key.
    expect((await api(f).respond(a, requestId, 'accept')).statusCode).toBe(400);
    const wrong = await api(f).respond(a, requestId, 'accept', fakeEnvelope(a.keyId, keyPair().keyId));
    expect(wrong.json().error).toMatchObject({ code: 'key_mismatch', which: 'recipient' });
    const resp = fakeEnvelope(a.keyId, b.keyId);
    const acc = await api(f).respond(a, requestId, 'accept', resp);
    expect(acc.json()).toEqual({ requestId, state: 'accepted' });
    await flush();
    expect((await postsTo(b)).find((p) => p.type === 'env')).toMatchObject({ spk: a.pubB64, env: resp, rq: requestId });
    expect((await api(f).list(b, 'out')).json().requests[0].state).toBe('accepted');
    const inAfter = (await api(f).list(a, 'in')).json().requests[0];
    expect(inAfter.state).toBe('accepted');
    expect(inAfter.envelope).toBeUndefined();
    expect(f.db.prepare('SELECT envelope FROM family_requests').get()).toEqual({ envelope: null });
    expect((await api(f).respond(a, requestId, 'decline')).statusCode).toBe(409);
    // The requester's lookup of A is now free (A answered).
    expect(f.db.prepare("SELECT kind FROM family_relay_log WHERE kind = 'resp'").all()).toHaveLength(1);
  });

  it('a decline is silent, starts the cooldown, and the requester sees pending then expired', async () => {
    f = await makeFamilyApp();
    const a = await verifiedUser(f, A);
    const b = await verifiedUser(f, B);
    const { requestId } = (await ask(b, a)).json();
    await flush();
    f.ntfy.posts.length = 0;
    expect((await api(f).respond(a, requestId, 'decline')).json()).toEqual({ requestId, state: 'declined' });
    await flush();
    expect(await postsTo(b)).toEqual([]);
    expect((await api(f).list(b, 'out')).json().requests[0].state).toBe('pending');
    expect((await api(f).list(a, 'in')).json().requests[0].state).toBe('declined');
    // Asking again before expiry looks like an open request.
    expect((await ask(b, a)).json().error.code).toBe('request_exists');

    f.clock.t += 7 * DAY + 1;
    f.services.family.prune();
    expect((await api(f).list(b, 'out')).json().requests[0].state).toBe('expired');
    // Inside the 30-day cooldown: accepted with 202, stored as suppressed, never delivered.
    const again = await ask(b, a);
    expect(again.statusCode).toBe(202);
    await flush();
    expect(await postsTo(a)).toEqual([]);
    const out = (await api(f).list(b, 'out')).json().requests;
    expect(out.find((x: { requestId: string }) => x.requestId === again.json().requestId).state).toBe('pending');
    expect((await api(f).list(a, 'in')).json().requests.map((x: { requestId: string }) => x.requestId)).toEqual([requestId]);
    expect((await api(f).me(a)).json().pendingIncomingRequests).toBe(0);
    expect((await api(f).respond(a, again.json().requestId, 'accept', fakeEnvelope(a.keyId, b.keyId))).statusCode).toBe(404);
    f.clock.t += 7 * DAY + 1;
    f.services.family.prune();
    expect((await api(f).list(b, 'out')).json().requests.find((x: { requestId: string }) => x.requestId === again.json().requestId).state).toBe('expired');
    // After the cooldown, a request is delivered again.
    f.clock.t += 16 * DAY + 1;
    f.services.family.prune();
    expect((await ask(b, a)).statusCode).toBe(202);
    await flush();
    expect((await postsTo(a)).some((p) => p.type === 'env')).toBe(true);
  });

  it('block: declined, number blocked, later relays dropped and lookups not found', async () => {
    f = await makeFamilyApp();
    const a = await verifiedUser(f, A);
    const b = await verifiedUser(f, B);
    const { requestId } = (await ask(b, a)).json();
    expect((await api(f).respond(a, requestId, 'block')).json().state).toBe('declined');
    expect((await api(f).blocks(a)).json()).toEqual({ count: 1 });
    await flush();
    f.ntfy.posts.length = 0;
    expect((await api(f).relay(b, a.keyId, fakeEnvelope(b.keyId, a.keyId))).statusCode).toBe(202);
    expect(f.ntfy.posts).toHaveLength(0);
    expect((await api(f).lookup(b, [A])).json().results[0]).toEqual({ number: A, found: false });
    expect((await api(f).list(b, 'out')).json().requests[0].state).toBe('pending');
    // The block follows the number to a new install.
    const b2 = await verifiedUser(f, B);
    expect((await api(f).lookup(b2, [A])).json().results[0].found).toBe(false);
  });

  it('concurrent answers: an accept being delivered wins; a racing accept, decline or block gets 409', async () => {
    f = await makeFamilyApp();
    const a = await verifiedUser(f, A);
    const b = await verifiedUser(f, B);
    const { requestId } = (await ask(b, a)).json();
    await flush();
    // Hold the accept's post open while the others arrive.
    let release!: () => void;
    const gate = new Promise<void>((r) => (release = r));
    const publish = f.ntfy.publisher.publish as unknown as { mockImplementationOnce: (fn: (...a: unknown[]) => Promise<boolean>) => void };
    publish.mockImplementationOnce(async () => {
      await gate;
      return true;
    });
    const accepting = api(f).respond(a, requestId, 'accept', fakeEnvelope(a.keyId, b.keyId));
    await new Promise((r) => setTimeout(r, 20));
    expect((await api(f).respond(a, requestId, 'accept', fakeEnvelope(a.keyId, b.keyId))).statusCode).toBe(409);
    expect((await api(f).respond(a, requestId, 'decline')).statusCode).toBe(409);
    expect((await api(f).respond(a, requestId, 'block')).statusCode).toBe(409);
    release();
    expect((await accepting).json()).toEqual({ requestId, state: 'accepted' });
    expect((await api(f).list(b, 'out')).json().requests[0].state).toBe('accepted');
  });

  it('a failed accept delivery leaves the request pending so it can be answered again', async () => {
    f = await makeFamilyApp();
    const a = await verifiedUser(f, A);
    const b = await verifiedUser(f, B);
    const { requestId } = (await ask(b, a)).json();
    await flush();
    f.ntfy.state.ok = false;
    expect((await api(f).respond(a, requestId, 'accept', fakeEnvelope(a.keyId, b.keyId))).statusCode).toBe(502);
    f.ntfy.state.ok = true;
    expect((await api(f).respond(a, requestId, 'decline')).json().state).toBe('declined');
  });

  it('adding a block declines pending requests from that number', async () => {
    f = await makeFamilyApp();
    const a = await verifiedUser(f, A);
    const b = await verifiedUser(f, B);
    const { requestId } = (await ask(b, a)).json();
    await api(f).block(a, B);
    expect((await api(f).list(a, 'in')).json().requests[0]).toMatchObject({ requestId, state: 'declined' });
    expect((await api(f).list(b, 'out')).json().requests[0].state).toBe('pending');
  });

  it('cancel by the requester only; cancelled requests are not pending for the recipient', async () => {
    f = await makeFamilyApp();
    const a = await verifiedUser(f, A);
    const b = await verifiedUser(f, B);
    const { requestId } = (await ask(b, a)).json();
    expect((await api(f).cancel(a, requestId)).statusCode).toBe(404);
    expect((await api(f).cancel(b, requestId)).statusCode).toBe(204);
    expect((await api(f).cancel(b, requestId)).statusCode).toBe(409);
    expect((await api(f).list(a, 'in')).json().requests[0]).toMatchObject({ state: 'cancelled' });
    expect((await api(f).list(a, 'in')).json().requests[0].envelope).toBeUndefined();
    expect((await api(f).respond(a, requestId, 'accept', fakeEnvelope(a.keyId, b.keyId))).statusCode).toBe(409);
    expect((await api(f).cancel(b, 'req_AAAAAAAAAAAAAAAA')).statusCode).toBe(404);
    expect((await api(f).cancel(b, 'nope')).statusCode).toBe(404);
    // A new request is allowed after a cancel.
    expect((await ask(b, a)).statusCode).toBe(202);
  });

  it('expires after 7 days by the maintenance timer; resolved rows are deleted after 30 days', async () => {
    f = await makeFamilyApp();
    const a = await verifiedUser(f, A);
    const b = await verifiedUser(f, B);
    const { requestId } = (await ask(b, a)).json();
    f.clock.t += 7 * DAY + 1;
    expect((await api(f).list(a, 'in')).json().requests[0].state).toBe('expired'); // even before prune
    expect((await api(f).respond(a, requestId, 'accept', fakeEnvelope(a.keyId, b.keyId))).statusCode).toBe(409);
    f.services.family.prune();
    expect(f.db.prepare('SELECT state, envelope FROM family_requests').get()).toEqual({ state: 'expired', envelope: null });
    f.clock.t += 31 * DAY;
    f.services.family.prune();
    expect(f.db.prepare('SELECT COUNT(*) AS n FROM family_requests').get()).toEqual({ n: 0 });
  });

  it('one open request per pair, a daily cap, an unanswered cap and a pending cap for the recipient', async () => {
    f = await makeFamilyApp({ FAMILY_REQUESTS_PER_DAY: '3', FAMILY_REQUEST_MAX_UNANSWERED: '2', FAMILY_MAX_PENDING_IN: '1' });
    const a = await verifiedUser(f, A);
    const b = await verifiedUser(f, B);
    const c = await verifiedUser(f, '+33612345678');
    const d = await verifiedUser(f, '+33612345679');
    expect((await ask(b, a)).statusCode).toBe(202);
    const dup = await ask(b, a);
    expect(dup.statusCode).toBe(409);
    expect(dup.json().error.code).toBe('request_exists');
    // a already has 1 pending: c's request is suppressed (still 202 for c).
    expect((await ask(c, a)).statusCode).toBe(202);
    expect((await api(f).list(a, 'in')).json().requests).toHaveLength(1);
    expect((await api(f).list(c, 'out')).json().requests[0].state).toBe('pending');
    // Unanswered cap: b has 1 open (a); a 2nd recipient is fine, a 3rd is not.
    expect((await ask(b, c)).statusCode).toBe(202);
    const unanswered = await ask(b, d);
    expect(unanswered.statusCode).toBe(429);
    // Daily cap counts every request made today.
    const first = (await api(f).list(b, 'out')).json().requests;
    for (const r of first) await api(f).cancel(b, r.requestId);
    expect((await ask(b, d)).statusCode).toBe(202);
    await api(f).cancel(b, (await api(f).list(b, 'out')).json().requests[0].requestId);
    const daily = await ask(b, c);
    expect(daily.statusCode).toBe(429);
    expect(daily.json().error.message).toMatch(/today/);
  });

  it('re-verifying cancels open requests in both directions', async () => {
    f = await makeFamilyApp();
    const a = await verifiedUser(f, A);
    const b = await verifiedUser(f, B);
    const { requestId } = (await ask(b, a)).json();
    await verifiedUser(f, B, b, keyPair()); // same number, same install, new key
    expect((await api(f).list(a, 'in')).json().requests[0]).toMatchObject({ requestId, state: 'cancelled' });
    expect((await api(f).respond(a, requestId, 'accept', fakeEnvelope(a.keyId, b.keyId))).statusCode).toBe(409);
  });

  it('only the recipient can respond, and the idempotency key replays', async () => {
    f = await makeFamilyApp();
    const a = await verifiedUser(f, A);
    const b = await verifiedUser(f, B);
    const env = fakeEnvelope(b.keyId, a.keyId);
    const r1 = await api(f).request(b, a.keyId, env, 'req-key-0001');
    const r2 = await api(f).request(b, a.keyId, env, 'req-key-0001');
    expect(r2.json()).toEqual(r1.json());
    expect((await api(f).respond(b, r1.json().requestId, 'decline')).statusCode).toBe(404);
    const c = await verifiedUser(f, '+33612345678');
    expect((await api(f).respond(c, r1.json().requestId, 'decline')).statusCode).toBe(404);
    expect((await api(f).request(b, a.keyId, fakeEnvelope(a.keyId, a.keyId))).json().error).toMatchObject({ code: 'key_mismatch', which: 'sender' });
  });
});
