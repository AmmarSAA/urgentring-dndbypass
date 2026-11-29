import type { DB } from '../db.js';
import type { Crypto } from '../crypto.js';

export class OptOutService {
  constructor(private readonly db: DB, private readonly crypto: Crypto, private readonly now: () => number = Date.now) {}

  recipientHash(e164: string): string {
    return this.crypto.hmac(`tel:${e164}`);
  }

  isBlocked(e164: string, deviceId?: string): boolean {
    const h = this.recipientHash(e164);
    if (this.db.prepare('SELECT 1 FROM blocklist WHERE recipient_hmac = ?').get(h)) return true;
    if (deviceId && this.db.prepare('SELECT 1 FROM device_blocklist WHERE device_id = ? AND recipient_hmac = ?').get(deviceId, h)) {
      return true;
    }
    return false;
  }

  block(e164: string, source: string): void {
    this.db
      .prepare('INSERT OR IGNORE INTO blocklist (recipient_hmac, source, created_at) VALUES (?,?,?)')
      .run(this.recipientHash(e164), source, this.now());
  }

  unblock(e164: string): void {
    this.db.prepare('DELETE FROM blocklist WHERE recipient_hmac = ?').run(this.recipientHash(e164));
  }

  /** STOP received on a Pro user's own number: only honoured if that device messaged them recently. */
  blockForDevice(deviceId: string, e164: string): boolean {
    const h = this.recipientHash(e164);
    const recent = this.db
      .prepare('SELECT 1 FROM send_log WHERE device_id = ? AND recipient_hmac = ? AND ts > ? LIMIT 1')
      .get(deviceId, h, this.now() - 30 * 86_400_000);
    if (!recent) return false;
    this.db
      .prepare('INSERT OR IGNORE INTO device_blocklist (device_id, recipient_hmac, created_at) VALUES (?,?,?)')
      .run(deviceId, h, this.now());
    return true;
  }

  unblockForDevice(deviceId: string, e164: string): void {
    this.db.prepare('DELETE FROM device_blocklist WHERE device_id = ? AND recipient_hmac = ?').run(deviceId, this.recipientHash(e164));
  }
}
