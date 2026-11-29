import { randomBytes, randomInt, timingSafeEqual } from 'node:crypto';
import type { Logger } from 'pino';
import type { Config } from '../../config.js';
import { isValidX25519Public, keyIdOf } from '../../crypto.js';
import { ApiError, maskPhone } from '../../errors.js';
import type { OptOutService } from '../optout.js';
import { WindowLimiter } from '../windowLimiter.js';
import type { OtpSender, OtpSenderName } from './otp.js';
import type { RelayService } from './relay.js';
import { DAY, HOUR, MOVED_TTL_MS, purgeFamilyRows, type FamilyStore } from './store.js';

interface OtpRow {
  id: string;
  device_id: string;
  number_hmac: string;
  number_masked: string;
  code_hmac: string;
  attempts: number;
  delivered_via: string;
  created_at: number;
  expires_at: number;
  consumed_at: number | null;
}

export interface FamilyMe {
  verified: boolean;
  moved: boolean;
  numberMasked?: string;
  keyId?: string;
  inbox?: { server: string; topic: string };
  verifiedAt?: string;
  inboxAlerts?: boolean;
  pendingIncomingRequests?: number;
}

export interface StartResult {
  verificationId: string;
  expiresInSec: number;
  resendAfterSec: number;
  deliveredVia: OtpSenderName;
}

/** Decodes a base64url X25519 public key, or 400 invalid_request. */
export function decodePublicKey(b64: unknown): Buffer {
  const bad = () => new ApiError(400, 'invalid_request', 'publicKey must be a valid 32-byte X25519 public key (base64url)');
  if (typeof b64 !== 'string' || !/^[A-Za-z0-9_-]{43}$/.test(b64)) throw bad();
  const pub = Buffer.from(b64, 'base64url');
  if (pub.length !== 32 || pub.toString('base64url') !== b64 || !isValidX25519Public(pub)) throw bad();
  return pub;
}

export class IdentityService {
  private readonly ipLimiter: WindowLimiter;
  private readonly confirmLimiter: WindowLimiter;

  constructor(
    private readonly cfg: Config,
    private readonly store: FamilyStore,
    private readonly optout: OptOutService,
    private readonly senders: OtpSender[],
    private readonly relay: RelayService,
    private readonly log: Logger,
  ) {
    this.ipLimiter = new WindowLimiter(cfg.OTP_PER_IP_PER_HOUR, HOUR, store.now);
    this.confirmLimiter = new WindowLimiter(cfg.OTP_CONFIRM_PER_DEVICE_PER_HOUR, HOUR, store.now);
  }

  me(deviceId: string): FamilyMe {
    const row = this.store.identityOf(deviceId);
    if (!row) {
      const moved = this.store.db.prepare('SELECT ts FROM family_moved WHERE device_id = ?').get(deviceId) as { ts: number } | undefined;
      return { verified: false, moved: !!moved && moved.ts > this.store.now() - MOVED_TTL_MS };
    }
    const pending = this.store.db
      .prepare("SELECT COUNT(*) AS n FROM family_requests WHERE to_device = ? AND state = 'pending' AND expires_at > ?")
      .get(deviceId, this.store.now()) as { n: number };
    return {
      verified: true,
      numberMasked: row.number_masked,
      keyId: row.key_id,
      inbox: { server: row.ntfy_server, topic: this.store.topicOf(row) },
      verifiedAt: new Date(row.verified_at).toISOString(),
      inboxAlerts: row.inbox_alerts === 1,
      moved: false,
      pendingIncomingRequests: pending.n,
    };
  }

  async start(deviceId: string, ip: string, phone: string, locale: string): Promise<StartResult> {
    const t = this.store.now();
    const numberHmac = this.store.keys.numberHmac(phone);

    const ipRetry = this.ipLimiter.hit(ip);
    if (ipRetry) throw new ApiError(429, 'rate_limited', 'Too many verification requests from this network', { retryAfter: ipRetry });

    // Resend gap for the same number from the same device.
    const last = this.store.db
      .prepare('SELECT created_at FROM family_otps WHERE device_id = ? AND number_hmac = ? AND consumed_at IS NULL ORDER BY created_at DESC LIMIT 1')
      .get(deviceId, numberHmac) as { created_at: number } | undefined;
    if (last && t - last.created_at < this.cfg.OTP_RESEND_AFTER_MS) {
      throw new ApiError(429, 'rate_limited', 'Wait before asking for another code', {
        retryAfter: Math.max(1, Math.ceil((last.created_at + this.cfg.OTP_RESEND_AFTER_MS - t) / 1000)),
      });
    }
    const num = `num:${numberHmac}`;
    this.store.checkEvents(num, this.cfg.OTP_PER_NUMBER_PER_HOUR, HOUR, 'Too many codes for this number; try again later');
    this.store.checkEvents(num, this.cfg.OTP_PER_NUMBER_PER_DAY, DAY, 'Too many codes for this number today');
    this.store.checkEvents(`dev:${deviceId}`, this.cfg.OTP_PER_DEVICE_PER_DAY, DAY, 'Too many verification attempts from this phone today');
    if (this.store.countEvents('global', t - DAY) >= this.cfg.OTP_GLOBAL_PER_DAY) {
      this.log.error({ cap: this.cfg.OTP_GLOBAL_PER_DAY }, 'family OTP global daily cap reached: verification paused');
      throw new ApiError(503, 'delivery_unavailable', 'Number verification is paused right now; please try again later');
    }
    // OTPs never bypass STOP.
    if (this.optout.isBlocked(phone)) {
      throw new ApiError(422, 'delivery_blocked', 'This number opted out of Urgent Ring messages. Send START to the Urgent Ring WhatsApp number, then try again.');
    }
    const senders = this.senders.filter((s) => s.available());
    if (!senders.length) throw new ApiError(503, 'delivery_unavailable', 'No way to send a verification code right now; please try again later');

    // Every attempt counts, successful or not.
    this.store.addEvent(num);
    this.store.addEvent(`dev:${deviceId}`);
    this.store.addEvent('global');

    const id = `vrf_${randomBytes(16).toString('base64url')}`;
    const code = String(randomInt(0, 1_000_000)).padStart(6, '0');
    let deliveredVia: OtpSenderName | null = null;
    let lastError: 'transient' | 'failed' = 'transient';
    for (const s of senders) {
      const o = await s.send(phone, code, locale, { verificationId: id });
      if (o.ok) {
        deliveredVia = s.name;
        break;
      }
      if (o.error === 'not_on_whatsapp') throw new ApiError(422, 'not_on_whatsapp', 'This number does not have WhatsApp');
      lastError = o.error;
      if (o.error === 'failed') break;
    }
    if (!deliveredVia) {
      this.log.warn({ error: lastError }, 'family OTP delivery failed');
      throw new ApiError(502, 'upstream_error', 'Could not send the code right now; please try again');
    }

    const now = this.store.now();
    this.store.db.transaction(() => {
      // A new code replaces any earlier unused one from this device.
      this.store.db.prepare('DELETE FROM family_otps WHERE device_id = ? AND consumed_at IS NULL').run(deviceId);
      this.store.db
        .prepare(
          `INSERT INTO family_otps (id, device_id, number_hmac, number_masked, code_hmac, attempts, delivered_via, created_at, expires_at)
           VALUES (?,?,?,?,?,0,?,?,?)`,
        )
        .run(id, deviceId, numberHmac, maskPhone(phone), this.store.keys.otpHmac(id, code), deliveredVia, now, now + this.cfg.OTP_TTL_MS);
    })();
    return {
      verificationId: id,
      expiresInSec: Math.round(this.cfg.OTP_TTL_MS / 1000),
      resendAfterSec: Math.round(this.cfg.OTP_RESEND_AFTER_MS / 1000),
      deliveredVia,
    };
  }

  async confirm(deviceId: string, verificationId: string, code: string, publicKeyB64: string, inboxAlerts: boolean): Promise<FamilyMe> {
    const retry = this.confirmLimiter.hit(deviceId);
    if (retry) throw new ApiError(429, 'rate_limited', 'Too many attempts', { retryAfter: retry });
    const pub = decodePublicKey(publicKeyB64);
    const db = this.store.db;
    const t = this.store.now();

    const row = db.prepare('SELECT * FROM family_otps WHERE id = ? AND device_id = ?').get(verificationId, deviceId) as OtpRow | undefined;
    if (!row || row.consumed_at !== null) throw new ApiError(404, 'not_found', 'Unknown or replaced verification; start again');
    const lockedRetry = () => Math.max(1, Math.ceil((row.created_at + this.cfg.OTP_RESEND_AFTER_MS - t) / 1000));
    if (row.attempts >= this.cfg.OTP_MAX_ATTEMPTS) throw new ApiError(429, 'otp_locked', 'Too many wrong codes; start again', { retryAfter: lockedRetry() });
    if (row.expires_at <= t) throw new ApiError(422, 'otp_expired', 'This code has expired; start again');

    const expected = Buffer.from(row.code_hmac, 'hex');
    const given = Buffer.from(this.store.keys.otpHmac(verificationId, /^\d{6}$/.test(code) ? code : 'x'), 'hex');
    if (!timingSafeEqual(expected, given) || !/^\d{6}$/.test(code)) {
      const attempts = row.attempts + 1;
      db.prepare('UPDATE family_otps SET attempts = ? WHERE id = ?').run(attempts, row.id);
      if (attempts >= this.cfg.OTP_MAX_ATTEMPTS) throw new ApiError(429, 'otp_locked', 'Too many wrong codes; start again', { retryAfter: lockedRetry() });
      throw new ApiError(422, 'otp_invalid', 'Wrong code', { attemptsLeft: this.cfg.OTP_MAX_ATTEMPTS - attempts });
    }

    const keyId = keyIdOf(pub);
    const dup = db.prepare('SELECT device_id FROM family_identities WHERE public_key = ? OR key_id = ?').get(pub, keyId) as { device_id: string } | undefined;
    if (dup && dup.device_id !== deviceId) throw new ApiError(409, 'conflict', 'This public key is already registered; generate a new key pair');

    const hints: { moved: { server: string; topic: string } | null; changed: string[] } = { moved: null, changed: [] };
    db.transaction(() => {
      // Number transfer: the newest confirmed install wins.
      const holder = this.store.identityByNumberHmac(row.number_hmac);
      if (holder && holder.device_id !== deviceId) {
        hints.moved = { server: holder.ntfy_server, topic: this.store.topicOf(holder) };
        hints.changed.push(...this.store.cancelRequestsOf(holder.device_id));
        this.store.retireKey(holder.key_id);
        db.prepare('DELETE FROM family_identities WHERE device_id = ?').run(holder.device_id);
        db.prepare('INSERT OR REPLACE INTO family_moved (device_id, ts) VALUES (?, ?)').run(holder.device_id, t);
      }
      // Re-verification on this device (same or another number) replaces its identity.
      const mine = this.store.identityOf(deviceId);
      if (mine) {
        hints.changed.push(...this.store.cancelRequestsOf(deviceId));
        if (mine.key_id !== keyId) this.store.retireKey(mine.key_id);
        db.prepare('DELETE FROM family_identities WHERE device_id = ?').run(deviceId);
      }
      db.prepare('DELETE FROM family_retired_keys WHERE key_id = ?').run(keyId);
      const topic = newTopic();
      const sealed = this.store.keys.sealTopic(topic, deviceId);
      db.prepare(
        `INSERT INTO family_identities (device_id, number_hmac, number_masked, public_key, key_id, key_epoch, topic_iv, topic_tag, topic_ct,
           ntfy_server, inbox_alerts, verified_at, updated_at) VALUES (?,?,?,?,?,1,?,?,?,?,?,?,?)`,
      ).run(deviceId, row.number_hmac, row.number_masked, pub, keyId, sealed.iv, sealed.tag, sealed.ct, this.cfg.FAMILY_NTFY_SERVER, inboxAlerts ? 1 : 0, t, t);
      db.prepare('UPDATE family_otps SET consumed_at = ? WHERE id = ?').run(t, row.id);
      db.prepare('DELETE FROM family_moved WHERE device_id = ?').run(deviceId);
    })();

    if (hints.moved) void this.relay.hint(hints.moved, 'number_moved');
    const peers = [...new Set(hints.changed)].filter((d) => d !== deviceId);
    if (peers.length) void this.relay.hintDevices(peers, 'requests_changed');
    return this.me(deviceId);
  }

  rotateKey(deviceId: string, publicKeyB64: string): { keyId: string } {
    const me = this.store.requireVerified(deviceId);
    const pub = decodePublicKey(publicKeyB64);
    const keyId = keyIdOf(pub);
    if (keyId === me.key_id) return { keyId };
    const subject = `rotk:${deviceId}`;
    this.store.checkEvents(subject, this.cfg.FAMILY_ROTATIONS_PER_DAY, DAY, 'Too many key changes today');
    const dup = this.store.db.prepare('SELECT 1 FROM family_identities WHERE public_key = ? OR key_id = ?').get(pub, keyId);
    if (dup) throw new ApiError(409, 'conflict', 'This public key is already registered; generate a new key pair');
    this.store.db.transaction(() => {
      this.store.retireKey(me.key_id);
      this.store.db.prepare('DELETE FROM family_retired_keys WHERE key_id = ?').run(keyId);
      this.store.db
        .prepare('UPDATE family_identities SET public_key = ?, key_id = ?, key_epoch = key_epoch + 1, updated_at = ? WHERE device_id = ?')
        .run(pub, keyId, this.store.now(), deviceId);
      this.store.addEvent(subject);
    })();
    return { keyId };
  }

  rotateInbox(deviceId: string): { inbox: { server: string; topic: string } } {
    this.store.requireVerified(deviceId);
    const subject = `roti:${deviceId}`;
    this.store.checkEvents(subject, this.cfg.FAMILY_ROTATIONS_PER_DAY, DAY, 'Too many inbox changes today');
    const topic = newTopic();
    const sealed = this.store.keys.sealTopic(topic, deviceId);
    this.store.db.transaction(() => {
      this.store.db
        .prepare('UPDATE family_identities SET topic_iv = ?, topic_tag = ?, topic_ct = ?, ntfy_server = ?, updated_at = ? WHERE device_id = ?')
        .run(sealed.iv, sealed.tag, sealed.ct, this.cfg.FAMILY_NTFY_SERVER, this.store.now(), deviceId);
      this.store.addEvent(subject);
    })();
    return { inbox: { server: this.cfg.FAMILY_NTFY_SERVER, topic } };
  }

  /** DELETE /v1/family/me. The device itself stays registered. */
  delete(deviceId: string): void {
    const me = this.store.identityOf(deviceId);
    const peers = me ? this.peersWithOpenRequests(deviceId) : [];
    this.store.db.transaction(() => purgeFamilyRows(this.store.db, deviceId, this.store.now()))();
    if (peers.length) void this.relay.hintDevices(peers, 'requests_changed');
  }

  private peersWithOpenRequests(deviceId: string): string[] {
    const rows = this.store.db
      .prepare(
        `SELECT DISTINCT CASE WHEN from_device = ? THEN to_device ELSE from_device END AS peer FROM family_requests
          WHERE (from_device = ? AND state = 'pending') OR (to_device = ? AND state IN ('pending','suppressed'))`,
      )
      .all(deviceId, deviceId, deviceId) as { peer: string }[];
    return rows.map((r) => r.peer);
  }
}

export function newTopic(): string {
  return `fam_${randomBytes(16).toString('base64url')}`;
}
