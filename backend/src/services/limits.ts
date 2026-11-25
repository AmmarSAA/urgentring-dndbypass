import type { Config } from '../config.js';
import type { Crypto } from '../crypto.js';
import type { DB } from '../db.js';
import { ApiError } from '../errors.js';

const HOUR = 3_600_000;
const DAY = 86_400_000;

export type Channel = 'whatsapp' | 'telegram';

/**
 * Abuse limits. Counters are keyed on the *subject*: the entitlement (purchase-token hash) when
 * the device has one, else the device. Moving a purchase to a fresh install therefore does not
 * reset quotas. Every attempt that reached a route counts, whatever its outcome (sent, queued,
 * failed, not_on_whatsapp), so failed sends cannot be used to drain the shared pool for free.
 */
export class LimitService {
  constructor(
    private readonly db: DB,
    private readonly cfg: Config,
    private readonly crypto: Crypto,
    private readonly now: () => number = Date.now,
  ) {}

  /** Returns a reason string if this subject/recipient pair would exceed a limit. */
  check(subject: string, channel: Channel, recipientHmac: string | null): string | null {
    const t = this.now();
    const perHour = this.count('subject = ? AND ts > ?', subject, t - HOUR);
    if (perHour >= this.cfg.DEVICE_LIMIT_PER_HOUR) return 'device_hourly';
    const perDay = this.count('subject = ? AND ts > ?', subject, t - DAY);
    if (perDay >= this.cfg.DEVICE_LIMIT_PER_DAY) return 'device_daily';

    if (channel === 'whatsapp' && recipientHmac) {
      const misses = this.count("subject = ? AND ts > ? AND status = 'not_on_whatsapp'", subject, t - DAY);
      if (misses >= this.cfg.DEVICE_NOT_ON_WA_PER_DAY) return 'not_on_whatsapp_daily';
      const rcpt = this.count('recipient_hmac = ? AND ts > ?', recipientHmac, t - HOUR);
      if (rcpt >= this.cfg.RECIPIENT_LIMIT_PER_HOUR) return 'recipient_hourly';
      const seen = this.db
        .prepare('SELECT 1 FROM send_log WHERE subject = ? AND recipient_hmac = ? AND ts > ? LIMIT 1')
        .get(subject, recipientHmac, t - DAY);
      if (!seen) {
        const distinct = this.db
          .prepare('SELECT COUNT(DISTINCT recipient_hmac) AS n FROM send_log WHERE subject = ? AND ts > ? AND recipient_hmac IS NOT NULL')
          .get(subject, t - DAY) as { n: number };
        if (distinct.n >= this.cfg.DEVICE_MAX_RECIPIENTS_PER_DAY) return 'distinct_recipients';
      }
    }
    return null;
  }

  record(deviceId: string, subject: string, channel: Channel, route: string | null, recipientHmac: string | null, status: string): number {
    const r = this.db
      .prepare('INSERT INTO send_log (device_id, subject, channel, route, recipient_hmac, status, ts) VALUES (?,?,?,?,?,?,?)')
      .run(deviceId, subject, channel, route, recipientHmac, status, this.now());
    return Number(r.lastInsertRowid);
  }

  update(rowId: number, route: string | null, status: string): void {
    this.db.prepare('UPDATE send_log SET route = ?, status = ? WHERE rowid = ?').run(route, status, rowId);
  }

  /** True if a recent lookup (any device) found this recipient is not on WhatsApp. */
  knownNotOnWhatsApp(recipientHmac: string): boolean {
    const row = this.db.prepare('SELECT ts FROM negative_lookups WHERE recipient_hmac = ?').get(recipientHmac) as { ts: number } | undefined;
    return !!row && this.now() - row.ts < this.cfg.NEGATIVE_LOOKUP_TTL_MS;
  }

  rememberNotOnWhatsApp(recipientHmac: string): void {
    this.db
      .prepare('INSERT INTO negative_lookups (recipient_hmac, ts) VALUES (?, ?) ON CONFLICT(recipient_hmac) DO UPDATE SET ts = excluded.ts')
      .run(recipientHmac, this.now());
  }

  prune(): void {
    this.db.prepare('DELETE FROM negative_lookups WHERE ts < ?').run(this.now() - this.cfg.NEGATIVE_LOOKUP_TTL_MS);
  }

  /**
   * Enforces SENDER_NAME_CHANGES_PER_DAY per subject (entitlement), so reinstalling or moving
   * the purchase does not unlock more names. The first name ever set does not count as a change.
   */
  checkSenderName(subject: string, name: string): void {
    const h = this.crypto.hmac(`name:${name}`);
    const row = this.db.prepare('SELECT * FROM subject_names WHERE subject = ?').get(subject) as
      | { sender_name_hmac: string; name_changes_day: string | null; name_changes: number }
      | undefined;
    if (row?.sender_name_hmac === h) return;
    const day = new Date(this.now()).toISOString().slice(0, 10);
    if (!row) {
      this.db.prepare('INSERT INTO subject_names (subject, sender_name_hmac) VALUES (?, ?)').run(subject, h);
      return;
    }
    const changes = row.name_changes_day === day ? row.name_changes : 0;
    if (changes >= this.cfg.SENDER_NAME_CHANGES_PER_DAY) {
      throw new ApiError(422, 'sender_name_locked', 'senderName was changed too many times today');
    }
    this.db
      .prepare('UPDATE subject_names SET sender_name_hmac = ?, name_changes_day = ?, name_changes = ? WHERE subject = ?')
      .run(h, day, changes + 1, subject);
  }

  private count(where: string, ...args: unknown[]): number {
    const row = this.db.prepare(`SELECT COUNT(*) AS n FROM send_log WHERE ${where}`).get(...args) as { n: number };
    return row.n;
  }
}
