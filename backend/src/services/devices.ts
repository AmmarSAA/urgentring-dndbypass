import { randomUUID } from 'node:crypto';
import type { DB } from '../db.js';
import { randomToken, safeEqual, sha256Hex } from '../crypto.js';
import { purgeFamilyRows } from './family/store.js';

export interface DeviceRow {
  id: string;
  token_hash: string;
  created_at: number;
  last_seen_at: number;
  sender_name_hmac: string | null;
  name_changes_day: string | null;
  name_changes: number;
}

export class DeviceService {
  constructor(private readonly db: DB, private readonly now: () => number = Date.now) {}

  register(platform?: string, appVersion?: string): { deviceId: string; token: string } {
    const id = randomUUID();
    const secret = randomToken(32);
    const ts = this.now();
    this.db
      .prepare('INSERT INTO devices (id, token_hash, platform, app_version, created_at, last_seen_at) VALUES (?,?,?,?,?,?)')
      .run(id, sha256Hex(secret), platform ?? null, appVersion ?? null, ts, ts);
    return { deviceId: id, token: `${id}.${secret}` };
  }

  /** Returns the device for a bearer token, or null. Constant-time hash comparison. */
  authenticate(bearer: string | undefined): DeviceRow | null {
    if (!bearer) return null;
    const m = /^Bearer\s+([0-9a-f-]{36})\.([A-Za-z0-9_-]{20,128})$/i.exec(bearer.trim());
    if (!m) return null;
    const [, id, secret] = m as unknown as [string, string, string];
    const row = this.db.prepare('SELECT * FROM devices WHERE id = ?').get(id) as DeviceRow | undefined;
    const presented = sha256Hex(secret);
    // Compare against a dummy hash when the row is missing so timing is uniform.
    const ok = safeEqual(presented, row?.token_hash ?? '0'.repeat(64));
    if (!row || !ok) return null;
    const ts = this.now();
    if (ts - row.last_seen_at > 60_000) {
      this.db.prepare('UPDATE devices SET last_seen_at = ? WHERE id = ?').run(ts, id);
    }
    return row;
  }

  get(id: string): DeviceRow | undefined {
    return this.db.prepare('SELECT * FROM devices WHERE id = ?').get(id) as DeviceRow | undefined;
  }

  /** Deletes every DB row tied to the device (WhatsApp logout is done by the caller first). */
  wipe(id: string): void {
    this.db.transaction(() => {
      purgeFamilyRows(this.db, id, this.now());
      const keys = this.db.prepare("SELECT key FROM wa_sessions WHERE device_id = ?").all(id) as { key: string }[];
      for (const k of keys) {
        this.db.prepare('DELETE FROM wa_auth WHERE session_key = ?').run(k.key);
      }
      this.db.prepare('DELETE FROM wa_sessions WHERE device_id = ?').run(id);
      this.db.prepare('DELETE FROM telegram_links WHERE device_id = ?').run(id);
      this.db.prepare('DELETE FROM telegram_codes WHERE device_id = ?').run(id);
      const ent = this.db.prepare('SELECT token_hash FROM entitlements WHERE device_id = ?').get(id) as { token_hash: string } | undefined;
      this.db.prepare('DELETE FROM entitlements WHERE device_id = ?').run(id);
      // The sender-name lock of a paid subscription survives (keyed on the purchase-token hash), so
      // wipe + restore cannot unlock more name changes. Operator grants ('ent:manual:<deviceId>') can
      // never be restored onto another install, so theirs is deleted with the device's own.
      const keepEnt = ent && !ent.token_hash.startsWith('manual:') ? `ent:${ent.token_hash}` : null;
      this.db.prepare('DELETE FROM subject_names WHERE subject = ?').run(`dev:${id}`);
      if (ent && !keepEnt) this.db.prepare('DELETE FROM subject_names WHERE subject = ?').run(`ent:${ent.token_hash}`);
      // Abuse counters that belong to a paid subscription survive without the device id or route,
      // so delete + reinstall + restore cannot reset the hourly/daily, per-recipient or
      // distinct-recipient quotas. recipient_hmac is kept for that: it is a keyed hash (HMAC with a
      // server secret), not a phone number. The rows expire with SEND_LOG_RETENTION_DAYS. Everything
      // else is deleted, including counters of operator grants.
      this.db
        .prepare(
          "UPDATE send_log SET device_id = '', route = NULL WHERE device_id = ? AND subject LIKE 'ent:%' AND subject NOT LIKE 'ent:manual:%'",
        )
        .run(id);
      this.db.prepare('DELETE FROM send_log WHERE device_id = ?').run(id);
      this.db.prepare('DELETE FROM device_blocklist WHERE device_id = ?').run(id);
      this.db.prepare('DELETE FROM idempotency WHERE device_id = ?').run(id);
      this.db.prepare('DELETE FROM devices WHERE id = ?').run(id);
    })();
  }
}
