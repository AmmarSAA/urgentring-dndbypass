import type { DB } from '../../db.js';
import type { FamilyKeys } from '../../crypto.js';
import { ApiError } from '../../errors.js';

export const DAY = 86_400_000;
export const HOUR = 3_600_000;
export const MOVED_TTL_MS = 30 * DAY;
export const RETIRED_KEY_TTL_MS = 30 * DAY;
export const RESOLVED_REQUEST_TTL_MS = 30 * DAY;
export const CAPS = ['inbox_v2'] as const;

export interface IdentityRow {
  device_id: string;
  number_hmac: string;
  number_masked: string;
  public_key: Buffer;
  key_id: string;
  key_epoch: number;
  topic_iv: Buffer;
  topic_tag: Buffer;
  topic_ct: Buffer;
  ntfy_server: string;
  inbox_alerts: number;
  verified_at: number;
  updated_at: number;
}

export interface RequestRow {
  id: string;
  from_device: string;
  from_key_id: string;
  from_number_hmac: string;
  to_device: string;
  to_key_id: string;
  to_number_hmac: string;
  envelope: Buffer | null;
  state: 'pending' | 'suppressed' | 'accepted' | 'declined' | 'expired' | 'cancelled';
  idem_key: string | null;
  created_at: number;
  expires_at: number;
  resolved_at: number | null;
}

/** Shared lookups used by every family service. */
export class FamilyStore {
  constructor(readonly db: DB, readonly keys: FamilyKeys, readonly now: () => number) {}

  identityOf(deviceId: string): IdentityRow | undefined {
    return this.db.prepare('SELECT * FROM family_identities WHERE device_id = ?').get(deviceId) as IdentityRow | undefined;
  }

  identityByKeyId(keyId: string): IdentityRow | undefined {
    return this.db.prepare('SELECT * FROM family_identities WHERE key_id = ?').get(keyId) as IdentityRow | undefined;
  }

  identityByNumberHmac(h: string): IdentityRow | undefined {
    return this.db.prepare('SELECT * FROM family_identities WHERE number_hmac = ?').get(h) as IdentityRow | undefined;
  }

  /** The caller's identity, or 403 not_verified. */
  requireVerified(deviceId: string): IdentityRow {
    const me = this.identityOf(deviceId);
    if (!me) throw new ApiError(403, 'not_verified', 'Verify your phone number first');
    return me;
  }

  topicOf(row: IdentityRow): string {
    return this.keys.openTopic({ iv: row.topic_iv, tag: row.topic_tag, ct: row.topic_ct }, row.device_id);
  }

  /** True if `blockerDevice` blocked the number `numberHmac`. */
  isBlocked(blockerDevice: string, numberHmac: string): boolean {
    return !!this.db.prepare('SELECT 1 FROM family_blocks WHERE blocker_device = ? AND blocked_number_hmac = ?').get(blockerDevice, numberHmac);
  }

  /** Persistent event counter (family_otp_events) for throttles that must survive a restart. */
  countEvents(subject: string, sinceMs: number): number {
    return (this.db.prepare('SELECT COUNT(*) AS n FROM family_otp_events WHERE subject = ? AND ts > ?').get(subject, sinceMs) as { n: number }).n;
  }

  oldestEvent(subject: string, sinceMs: number): number | null {
    const r = this.db.prepare('SELECT MIN(ts) AS t FROM family_otp_events WHERE subject = ? AND ts > ?').get(subject, sinceMs) as { t: number | null };
    return r.t;
  }

  addEvent(subject: string): void {
    this.db.prepare('INSERT INTO family_otp_events (subject, ts) VALUES (?, ?)').run(subject, this.now());
  }

  /** Throws 429 if `subject` already has `max` events in the last `windowMs`. */
  checkEvents(subject: string, max: number, windowMs: number, message: string): void {
    const since = this.now() - windowMs;
    if (this.countEvents(subject, since) >= max) {
      const oldest = this.oldestEvent(subject, since) ?? this.now();
      throw new ApiError(429, 'rate_limited', message, { retryAfter: Math.max(1, Math.ceil((oldest + windowMs - this.now()) / 1000)) });
    }
  }

  getIdempotent(deviceId: string, key: string): unknown | undefined {
    const r = this.db
      .prepare('SELECT response FROM family_idempotency WHERE device_id = ? AND key = ? AND ts > ?')
      .get(deviceId, key, this.now() - DAY) as { response: string } | undefined;
    return r ? JSON.parse(r.response) : undefined;
  }

  putIdempotent(deviceId: string, key: string, response: unknown): void {
    this.db
      .prepare('INSERT OR REPLACE INTO family_idempotency (device_id, key, response, ts) VALUES (?,?,?,?)')
      .run(deviceId, key, JSON.stringify(response), this.now());
  }

  retireKey(keyId: string): void {
    this.db.prepare('INSERT OR REPLACE INTO family_retired_keys (key_id, retired_at) VALUES (?, ?)').run(keyId, this.now());
  }

  /**
   * Cancels every open request to or from `deviceId` (re-verification, transfer). Returns the
   * other devices whose request lists changed, for best-effort `requests_changed` hints.
   */
  cancelRequestsOf(deviceId: string): string[] {
    const rows = this.db
      .prepare(
        `SELECT from_device, to_device, state FROM family_requests
          WHERE (from_device = ? OR to_device = ?) AND state IN ('pending','suppressed')`,
      )
      .all(deviceId, deviceId) as { from_device: string; to_device: string; state: string }[];
    this.db
      .prepare(
        `UPDATE family_requests SET state = 'cancelled', envelope = NULL, resolved_at = ?
          WHERE (from_device = ? OR to_device = ?) AND state IN ('pending','suppressed')`,
      )
      .run(this.now(), deviceId, deviceId);
    const peers = new Set<string>();
    for (const r of rows) {
      // A suppressed request was never shown to its recipient: nothing changed for them.
      if (r.from_device === deviceId && r.state === 'pending') peers.add(r.to_device);
      if (r.to_device === deviceId) peers.add(r.from_device);
    }
    return [...peers];
  }
}

/**
 * Deletes every family row that belongs to the device: identity (number HMAC, masked number,
 * key, topic), requests to or from it, its blocks, its own declines' cooldowns, lookup, relay,
 * OTP and idempotency rows, and its moved tombstone. The key id is kept in
 * family_retired_keys (no device id) so `key_mismatch` looks the same as for an unknown key.
 *
 * Kept on purpose: blocks and decline cooldowns that *other* users created against this number
 * (their data, keyed hashes; cooldowns expire after 30 d), and the throttle counters in
 * family_otp_events (timestamps only, pruned after 24 h), so deleting and re-verifying cannot
 * reset the per-number, per-device or rotation limits.
 */
export function purgeFamilyRows(db: DB, deviceId: string, now: number): void {
  const id = db.prepare('SELECT key_id, number_hmac FROM family_identities WHERE device_id = ?').get(deviceId) as
    | { key_id: string; number_hmac: string }
    | undefined;
  if (id) {
    db.prepare('INSERT OR REPLACE INTO family_retired_keys (key_id, retired_at) VALUES (?, ?)').run(id.key_id, now);
    db.prepare('DELETE FROM family_pair_cooldowns WHERE to_number_hmac = ?').run(id.number_hmac);
  }
  db.prepare('DELETE FROM family_identities WHERE device_id = ?').run(deviceId);
  db.prepare('DELETE FROM family_requests WHERE from_device = ? OR to_device = ?').run(deviceId, deviceId);
  db.prepare('DELETE FROM family_blocks WHERE blocker_device = ?').run(deviceId);
  db.prepare('DELETE FROM family_lookup_log WHERE device_id = ?').run(deviceId);
  db.prepare('DELETE FROM family_relay_log WHERE from_device = ? OR to_device = ?').run(deviceId, deviceId);
  db.prepare('DELETE FROM family_idempotency WHERE device_id = ?').run(deviceId);
  db.prepare('DELETE FROM family_otps WHERE device_id = ?').run(deviceId);
  db.prepare('DELETE FROM family_moved WHERE device_id = ?').run(deviceId);
}
