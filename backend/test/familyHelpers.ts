import { createCipheriv, createDecipheriv, createHash, createPublicKey, diffieHellman, generateKeyPairSync, hkdfSync, randomBytes, type KeyObject } from 'node:crypto';
import { vi } from 'vitest';
import { keyIdOf } from '../src/crypto.js';
import type { OtpSender, OtpSendOutcome, OtpSenderName } from '../src/services/family/otp.js';
import type { NtfyPublisher } from '../src/services/family/relay.js';
import { makeTestApp, register, type TestApp } from './helpers.js';

export function fakeNtfy() {
  const posts: { server: string; topic: string; body: any }[] = [];
  const state = { ok: true };
  const publisher: NtfyPublisher = {
    publish: vi.fn(async (server: string, topic: string, body: string) => {
      if (!state.ok) return false;
      posts.push({ server, topic, body: JSON.parse(body) });
      return true;
    }),
  };
  return { publisher, posts, state };
}

export function fakeOtp(name: OtpSenderName = 'whatsapp_cloud') {
  const sent: { to: string; code: string; locale: string }[] = [];
  const state: { available: boolean; outcome: OtpSendOutcome } = { available: true, outcome: { ok: true } };
  const sender: OtpSender = {
    name,
    available: () => state.available,
    send: vi.fn(async (to: string, code: string, locale: string) => {
      if (state.outcome.ok) sent.push({ to, code, locale });
      return state.outcome;
    }),
  };
  return { sender, sent, state, lastCode: () => sent[sent.length - 1]!.code };
}

export interface KeyPair {
  pub: Buffer;
  priv: KeyObject;
  pubB64: string;
  keyId: string;
}

export function keyPair(): KeyPair {
  const { publicKey, privateKey } = generateKeyPairSync('x25519');
  const pub = Buffer.from(publicKey.export({ format: 'jwk' }).x!, 'base64url');
  return { pub, priv: privateKey, pubB64: pub.toString('base64url'), keyId: keyIdOf(pub) };
}

const pubObj = (raw: Buffer) => createPublicKey({ key: { kty: 'OKP', crv: 'X25519', x: raw.toString('base64url') }, format: 'jwk' });

/** Opaque envelope with a valid header and random "ciphertext" (the server only reads the header). */
export function fakeEnvelope(fromKeyId: string, toKeyId: string, ctLen = 256 + 16, version = 2, suite = 1): string {
  return Buffer.concat([
    Buffer.from([version, suite]),
    Buffer.from(fromKeyId, 'base64url'),
    Buffer.from(toKeyId, 'base64url'),
    randomBytes(32),
    randomBytes(12),
    randomBytes(ctLen),
  ]).toString('base64url');
}

/** Reference implementation of FAMILY_V2.md section 6.3 (what the app does). */
export function seal(sender: KeyPair, recipientPub: Buffer, plaintext: Buffer): string {
  const eph = generateKeyPairSync('x25519');
  const ephPub = Buffer.from(eph.publicKey.export({ format: 'jwk' }).x!, 'base64url');
  const nonce = randomBytes(12);
  const header = Buffer.concat([Buffer.from([2, 1]), Buffer.from(sender.keyId, 'base64url'), Buffer.from(keyIdOf(recipientPub), 'base64url'), ephPub, nonce]);
  const dh1 = diffieHellman({ privateKey: eph.privateKey, publicKey: pubObj(recipientPub) });
  const dh2 = diffieHellman({ privateKey: sender.priv, publicKey: pubObj(recipientPub) });
  const key = deriveKey(dh1, dh2, header, sender.pub, recipientPub);
  const c = createCipheriv('aes-256-gcm', key, nonce);
  c.setAAD(header);
  const ct = Buffer.concat([c.update(plaintext), c.final(), c.getAuthTag()]);
  return Buffer.concat([header, ct]).toString('base64url');
}

export function open(recipient: KeyPair, senderPub: Buffer, envelope: string): Buffer {
  const b = Buffer.from(envelope, 'base64url');
  const header = b.subarray(0, 78);
  const ephPub = b.subarray(34, 66);
  const nonce = b.subarray(66, 78);
  const body = b.subarray(78);
  const dh1 = diffieHellman({ privateKey: recipient.priv, publicKey: pubObj(ephPub) });
  const dh2 = diffieHellman({ privateKey: recipient.priv, publicKey: pubObj(senderPub) });
  const key = deriveKey(dh1, dh2, header, senderPub, recipient.pub);
  const d = createDecipheriv('aes-256-gcm', key, nonce);
  d.setAAD(header);
  d.setAuthTag(body.subarray(body.length - 16));
  return Buffer.concat([d.update(body.subarray(0, body.length - 16)), d.final()]);
}

function deriveKey(dh1: Buffer, dh2: Buffer, header: Buffer, sPub: Buffer, rPub: Buffer): Buffer {
  const salt = createHash('sha256').update(header.subarray(0, 66)).digest();
  const info = Buffer.concat([Buffer.from('UrgentRing family v2', 'utf8'), sPub, rPub]);
  return Buffer.from(hkdfSync('sha256', Buffer.concat([dh1, dh2]), salt, info, 32));
}

export const flush = () => new Promise((r) => setTimeout(r, 5));

export async function makeFamilyApp(env: Record<string, string> = {}, extra: { otpSenders?: OtpSender[] } = {}) {
  const clock = { t: Date.UTC(2026, 11, 1, 10) };
  const ntfy = fakeNtfy();
  const otp = fakeOtp();
  const t = await makeTestApp({
    env: { DEVICE_REGISTRATIONS_PER_IP_PER_HOUR: '1000', OTP_PER_IP_PER_HOUR: '1000', FAMILY_LOOKUP_PER_IP_PER_HOUR: '1000', ...env },
    deps: { now: () => clock.t, ntfy: ntfy.publisher, otpSenders: extra.otpSenders ?? [otp.sender] },
  });
  return { ...t, clock, ntfy, otp };
}

export type FamilyApp = Awaited<ReturnType<typeof makeFamilyApp>>;
export type Device = Awaited<ReturnType<typeof register>>;
export type Verified = Device & KeyPair & { phone: string };

export function api(t: TestApp) {
  return {
    start: (d: Device, phoneNumber: string, extra: Record<string, unknown> = {}) =>
      t.app.inject({ method: 'POST', url: '/v1/family/verify/start', headers: d.auth, payload: { phoneNumber, channel: 'whatsapp', ...extra } }),
    confirm: (d: Device, verificationId: string, code: string, publicKey: string) =>
      t.app.inject({ method: 'POST', url: '/v1/family/verify/confirm', headers: d.auth, payload: { verificationId, code, publicKey } }),
    me: (d: Device) => t.app.inject({ method: 'GET', url: '/v1/family/me', headers: d.auth }),
    lookup: (d: Device, numbers: string[]) => t.app.inject({ method: 'POST', url: '/v1/family/lookup', headers: d.auth, payload: { numbers } }),
    relay: (d: Device, to: string, envelope: string, idempotencyKey = randomBytes(8).toString('hex')) =>
      t.app.inject({ method: 'POST', url: '/v1/family/relay', headers: d.auth, payload: { to, envelope, idempotencyKey } }),
    request: (d: Device, to: string, envelope: string, idempotencyKey = randomBytes(8).toString('hex')) =>
      t.app.inject({ method: 'POST', url: '/v1/family/requests', headers: d.auth, payload: { to, envelope, idempotencyKey } }),
    list: (d: Device, dir?: 'in' | 'out') => t.app.inject({ method: 'GET', url: `/v1/family/requests${dir ? `?dir=${dir}` : ''}`, headers: d.auth }),
    respond: (d: Device, id: string, decision: string, envelope?: string) =>
      t.app.inject({ method: 'POST', url: `/v1/family/requests/${id}/respond`, headers: d.auth, payload: { decision, ...(envelope ? { envelope } : {}) } }),
    cancel: (d: Device, id: string) => t.app.inject({ method: 'DELETE', url: `/v1/family/requests/${id}`, headers: d.auth }),
    block: (d: Device, number: string) => t.app.inject({ method: 'POST', url: '/v1/family/blocks', headers: d.auth, payload: { number } }),
    unblock: (d: Device, number: string) => t.app.inject({ method: 'DELETE', url: '/v1/family/blocks', headers: d.auth, payload: { number } }),
    blocks: (d: Device) => t.app.inject({ method: 'GET', url: '/v1/family/blocks', headers: d.auth }),
    deleteMe: (d: Device) => t.app.inject({ method: 'DELETE', url: '/v1/family/me', headers: d.auth }),
  };
}

/** Registers a device and verifies `phone` on it (advancing the clock past the resend gap). */
export async function verifiedUser(f: FamilyApp, phone: string, device?: Device, kp: KeyPair = keyPair()): Promise<Verified> {
  const a = api(f);
  const d = device ?? (await register(f));
  const s = await a.start(d, phone);
  if (s.statusCode !== 202) throw new Error(`start failed: ${s.statusCode} ${s.body}`);
  const c = await a.confirm(d, s.json().verificationId, f.otp.lastCode(), kp.pubB64);
  if (c.statusCode !== 200) throw new Error(`confirm failed: ${c.statusCode} ${c.body}`);
  f.clock.t += 61_000;
  return { ...d, ...kp, phone };
}

/** Every family row that mentions a device id (for deletion tests). */
export function familyRowsFor(f: FamilyApp, deviceId: string): Record<string, number> {
  const q = (sql: string, ...p: unknown[]) => (f.db.prepare(sql).get(...p) as { n: number }).n;
  return {
    identities: q('SELECT COUNT(*) AS n FROM family_identities WHERE device_id = ?', deviceId),
    otps: q('SELECT COUNT(*) AS n FROM family_otps WHERE device_id = ?', deviceId),
    requests: q('SELECT COUNT(*) AS n FROM family_requests WHERE from_device = ? OR to_device = ?', deviceId, deviceId),
    blocks: q('SELECT COUNT(*) AS n FROM family_blocks WHERE blocker_device = ?', deviceId),
    lookups: q('SELECT COUNT(*) AS n FROM family_lookup_log WHERE device_id = ?', deviceId),
    relays: q('SELECT COUNT(*) AS n FROM family_relay_log WHERE from_device = ? OR to_device = ?', deviceId, deviceId),
    idempotency: q('SELECT COUNT(*) AS n FROM family_idempotency WHERE device_id = ?', deviceId),
    moved: q('SELECT COUNT(*) AS n FROM family_moved WHERE device_id = ?', deviceId),
  };
}
