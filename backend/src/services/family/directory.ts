import type { Config } from '../../config.js';
import { ApiError } from '../../errors.js';
import { WindowLimiter } from '../windowLimiter.js';
import { retryAfter } from './relay.js';
import { CAPS, DAY, HOUR, type FamilyStore } from './store.js';

export type LookupResult =
  | { number: string; found: true; keyId: string; publicKey: string; caps: string[] }
  | { number: string; found: false };

/**
 * Contact discovery (FAMILY_V2.md section 1.7). Verified callers only. Returns a public key, its
 * id and capabilities, nothing else. Plaintext numbers are hashed and dropped; the only thing
 * stored is the rate-limit row (device, target HMAC, time).
 */
export class DirectoryService {
  private readonly ipLimiter: WindowLimiter;

  private readonly senderCheckLimiter: WindowLimiter;

  constructor(private readonly cfg: Config, private readonly store: FamilyStore) {
    this.ipLimiter = new WindowLimiter(cfg.FAMILY_LOOKUP_PER_IP_PER_HOUR, HOUR, store.now);
    this.senderCheckLimiter = new WindowLimiter(cfg.FAMILY_SENDER_CHECKS_PER_HOUR, HOUR, store.now);
  }

  /**
   * Sender-bound check for an incoming message: "is `number` the owner of `senderKeyId`?",
   * asked by a device that `senderKeyId`'s install really messaged in the last 24 h. Free (not
   * counted against the lookup quota), so a verified stranger can't burn a victim's lookups by
   * sending envelopes that claim other numbers. It reveals nothing beyond that message: the
   * answer is `found` only when the number belongs to the sender, else `found: false`. Returns
   * null when there is no such recent message (the caller then does a normal, counted lookup).
   */
  private senderBound(deviceId: string, me: { number_hmac: string }, number: string, senderKeyId: string): LookupResult | null {
    const sender = this.store.identityByKeyId(senderKeyId);
    if (!sender || sender.device_id === deviceId) return null;
    const t = this.store.now();
    const messaged = this.store.db
      .prepare('SELECT 1 FROM family_relay_log WHERE from_device = ? AND to_device = ? AND ts > ? LIMIT 1')
      .get(sender.device_id, deviceId, t - DAY);
    if (!messaged) return null;
    const retry = this.senderCheckLimiter.hit(deviceId);
    if (retry) throw new ApiError(429, 'rate_limited', 'Too many sender checks this hour', { retryAfter: retry });
    const isSender = this.store.keys.numberHmac(number) === sender.number_hmac;
    if (!isSender || this.store.isBlocked(sender.device_id, me.number_hmac)) return { number, found: false };
    return { number, found: true, keyId: sender.key_id, publicKey: sender.public_key.toString('base64url'), caps: [...CAPS] };
  }

  lookup(deviceId: string, ip: string, numbers: string[], senderKeyId?: string): { results: LookupResult[] } {
    const me = this.store.requireVerified(deviceId);
    if (senderKeyId !== undefined) {
      if (numbers.length !== 1) throw new ApiError(400, 'invalid_request', 'senderKeyId needs exactly one number');
      const bound = this.senderBound(deviceId, me, numbers[0]!, senderKeyId);
      if (bound) return { results: [bound] };
    }
    const db = this.store.db;
    const t = this.store.now();
    const hashes = numbers.map((n) => this.store.keys.numberHmac(n));
    const targets = hashes.map((h) => (h === me.number_hmac ? undefined : this.store.identityByNumberHmac(h)));

    // Free lookups: the target's device relayed a message or request to the caller in the last 24 h.
    const freeStmt = db.prepare('SELECT 1 FROM family_relay_log WHERE from_device = ? AND to_device = ? AND ts > ? LIMIT 1');
    const free = targets.map((row) => !!row && !!freeStmt.get(row.device_id, deviceId, t - DAY));
    const counted = [...new Set(hashes.filter((_, i) => !free[i]))];

    if (counted.length) {
      const ipRetry = this.ipLimiter.hit(ip);
      if (ipRetry) throw new ApiError(429, 'rate_limited', 'Too many lookups from this network', { retryAfter: ipRetry });
      const calls = db
        .prepare('SELECT COUNT(*) AS n, MIN(ts) AS first FROM family_lookup_log WHERE device_id = ? AND target_hmac IS NULL AND ts > ?')
        .get(deviceId, t - HOUR) as { n: number; first: number | null };
      if (calls.n >= this.cfg.FAMILY_LOOKUP_PER_HOUR) {
        throw new ApiError(429, 'rate_limited', 'Too many lookups this hour', { retryAfter: retryAfter(calls.first, t) });
      }
      const seen = new Set(
        (db.prepare('SELECT DISTINCT target_hmac AS h FROM family_lookup_log WHERE device_id = ? AND target_hmac IS NOT NULL AND ts > ?').all(deviceId, t - DAY) as {
          h: string;
        }[]).map((r) => r.h),
      );
      const fresh = counted.filter((h) => !seen.has(h));
      if (seen.size + fresh.length > this.cfg.FAMILY_LOOKUP_DISTINCT_PER_DAY) {
        const first = (db.prepare('SELECT MIN(ts) AS t FROM family_lookup_log WHERE device_id = ? AND target_hmac IS NOT NULL AND ts > ?').get(deviceId, t - DAY) as {
          t: number | null;
        }).t;
        throw new ApiError(429, 'rate_limited', 'Too many different numbers looked up today', { retryAfter: retryAfter(first, t, DAY) });
      }
      db.transaction(() => {
        const ins = db.prepare('INSERT INTO family_lookup_log (device_id, target_hmac, ts) VALUES (?,?,?)');
        ins.run(deviceId, null, t);
        for (const h of fresh) ins.run(deviceId, h, t);
      })();
    }

    return {
      results: numbers.map((number, i): LookupResult => {
        const row = targets[i];
        // Unverified, the caller's own number, and numbers whose owner blocked the caller all look the same.
        if (!row || this.store.isBlocked(row.device_id, me.number_hmac)) return { number, found: false };
        return { number, found: true, keyId: row.key_id, publicKey: row.public_key.toString('base64url'), caps: [...CAPS] };
      }),
    };
  }
}
