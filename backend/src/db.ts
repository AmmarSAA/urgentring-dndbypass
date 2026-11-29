import Database from 'better-sqlite3';
import { mkdirSync } from 'node:fs';
import { dirname } from 'node:path';

export type DB = Database.Database;

const MIGRATIONS: string[] = [
  `
  CREATE TABLE devices (
    id TEXT PRIMARY KEY,
    token_hash TEXT NOT NULL,
    platform TEXT,
    app_version TEXT,
    created_at INTEGER NOT NULL,
    last_seen_at INTEGER NOT NULL,
    sender_name_hmac TEXT,
    name_changes_day TEXT,
    name_changes INTEGER NOT NULL DEFAULT 0
  );

  CREATE TABLE entitlements (
    device_id TEXT PRIMARY KEY REFERENCES devices(id) ON DELETE CASCADE,
    tier TEXT NOT NULL,
    product_id TEXT NOT NULL,
    token_hash TEXT NOT NULL UNIQUE,
    state TEXT NOT NULL,
    expiry_ms INTEGER NOT NULL,
    auto_renewing INTEGER NOT NULL DEFAULT 0,
    acknowledged INTEGER NOT NULL DEFAULT 0,
    updated_at INTEGER NOT NULL
  );

  CREATE TABLE telegram_links (
    device_id TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
    chat_id TEXT NOT NULL,
    chat_type TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    PRIMARY KEY (device_id, chat_id)
  );
  CREATE INDEX telegram_links_chat ON telegram_links(chat_id);

  CREATE TABLE telegram_codes (
    code_hash TEXT PRIMARY KEY,
    device_id TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
    created_at INTEGER NOT NULL,
    expires_at INTEGER NOT NULL,
    used_at INTEGER
  );
  CREATE INDEX telegram_codes_device ON telegram_codes(device_id, created_at);

  CREATE TABLE wa_sessions (
    key TEXT PRIMARY KEY,
    kind TEXT NOT NULL CHECK (kind IN ('pool','user')),
    device_id TEXT REFERENCES devices(id) ON DELETE CASCADE,
    phone TEXT,
    phone_masked TEXT NOT NULL,
    status TEXT NOT NULL,
    last_error TEXT,
    connected_since INTEGER,
    disconnects INTEGER NOT NULL DEFAULT 0,
    sent_total INTEGER NOT NULL DEFAULT 0,
    failed_total INTEGER NOT NULL DEFAULT 0,
    last_sent_at INTEGER,
    tier_lapsed_since INTEGER,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL
  );

  CREATE TABLE wa_auth (
    session_key TEXT NOT NULL,
    item_key TEXT NOT NULL,
    iv BLOB NOT NULL,
    tag BLOB NOT NULL,
    ct BLOB NOT NULL,
    PRIMARY KEY (session_key, item_key)
  );

  CREATE TABLE pool_sends (
    session_key TEXT NOT NULL,
    ts INTEGER NOT NULL
  );
  CREATE INDEX pool_sends_key_ts ON pool_sends(session_key, ts);

  CREATE TABLE send_log (
    device_id TEXT NOT NULL,
    channel TEXT NOT NULL,
    route TEXT,
    recipient_hmac TEXT,
    status TEXT NOT NULL,
    ts INTEGER NOT NULL
  );
  CREATE INDEX send_log_device_ts ON send_log(device_id, ts);
  CREATE INDEX send_log_recipient_ts ON send_log(recipient_hmac, ts);

  CREATE TABLE blocklist (
    recipient_hmac TEXT PRIMARY KEY,
    source TEXT NOT NULL,
    created_at INTEGER NOT NULL
  );

  CREATE TABLE device_blocklist (
    device_id TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
    recipient_hmac TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    PRIMARY KEY (device_id, recipient_hmac)
  );

  CREATE TABLE idempotency (
    device_id TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
    key TEXT NOT NULL,
    response TEXT NOT NULL,
    ts INTEGER NOT NULL,
    PRIMARY KEY (device_id, key)
  );
  `,
  // v2: abuse limits keyed on the entitlement ("subject") instead of the device, restore
  // (entitlement move) history, per-subject sender-name lock, negative WhatsApp lookup cache.
  `
  ALTER TABLE send_log ADD COLUMN subject TEXT;
  UPDATE send_log SET subject = 'dev:' || device_id WHERE subject IS NULL;
  CREATE INDEX send_log_subject_ts ON send_log(subject, ts);

  CREATE TABLE entitlement_moves (
    token_hash TEXT NOT NULL,
    ts INTEGER NOT NULL
  );
  CREATE INDEX entitlement_moves_token_ts ON entitlement_moves(token_hash, ts);

  CREATE TABLE subject_names (
    subject TEXT PRIMARY KEY,
    sender_name_hmac TEXT NOT NULL,
    name_changes_day TEXT,
    name_changes INTEGER NOT NULL DEFAULT 0
  );

  CREATE TABLE negative_lookups (
    recipient_hmac TEXT PRIMARY KEY,
    ts INTEGER NOT NULL
  );
  `,
  // v3: Family v2 (FAMILY_V2.md section 3). No plaintext number or location is stored. Numbers
  // are HMACs under the separate directory key; inbox topics are AES-GCM sealed at rest.
  `
  CREATE TABLE family_identities (
    device_id TEXT PRIMARY KEY REFERENCES devices(id) ON DELETE CASCADE,
    number_hmac TEXT NOT NULL UNIQUE,
    number_masked TEXT NOT NULL,
    public_key BLOB NOT NULL UNIQUE,
    key_id TEXT NOT NULL UNIQUE,
    key_epoch INTEGER NOT NULL DEFAULT 1,
    topic_iv BLOB NOT NULL,
    topic_tag BLOB NOT NULL,
    topic_ct BLOB NOT NULL,
    ntfy_server TEXT NOT NULL,
    inbox_alerts INTEGER NOT NULL DEFAULT 1,
    verified_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL
  );

  CREATE TABLE family_retired_keys (
    key_id TEXT PRIMARY KEY,
    retired_at INTEGER NOT NULL
  );

  CREATE TABLE family_otps (
    id TEXT PRIMARY KEY,
    device_id TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
    number_hmac TEXT NOT NULL,
    number_masked TEXT NOT NULL,
    code_hmac TEXT NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0,
    delivered_via TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    expires_at INTEGER NOT NULL,
    consumed_at INTEGER
  );
  CREATE INDEX family_otps_device ON family_otps(device_id, created_at);

  CREATE TABLE family_otp_events (
    subject TEXT NOT NULL,
    ts INTEGER NOT NULL
  );
  CREATE INDEX family_otp_events_subject_ts ON family_otp_events(subject, ts);

  CREATE TABLE family_requests (
    id TEXT PRIMARY KEY,
    from_device TEXT NOT NULL,
    from_key_id TEXT NOT NULL,
    from_number_hmac TEXT NOT NULL,
    to_device TEXT NOT NULL,
    to_key_id TEXT NOT NULL,
    to_number_hmac TEXT NOT NULL,
    envelope BLOB,
    state TEXT NOT NULL CHECK (state IN ('pending','suppressed','accepted','declined','expired','cancelled')),
    idem_key TEXT,
    created_at INTEGER NOT NULL,
    expires_at INTEGER NOT NULL,
    resolved_at INTEGER
  );
  CREATE INDEX family_requests_to ON family_requests(to_device, state);
  CREATE INDEX family_requests_from ON family_requests(from_device, state);
  CREATE INDEX family_requests_pair ON family_requests(from_number_hmac, to_number_hmac, state);

  CREATE TABLE family_pair_cooldowns (
    from_number_hmac TEXT NOT NULL,
    to_number_hmac TEXT NOT NULL,
    until INTEGER NOT NULL,
    PRIMARY KEY (from_number_hmac, to_number_hmac)
  );

  CREATE TABLE family_blocks (
    blocker_device TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
    blocked_number_hmac TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    PRIMARY KEY (blocker_device, blocked_number_hmac)
  );

  CREATE TABLE family_lookup_log (
    device_id TEXT NOT NULL,
    target_hmac TEXT,
    ts INTEGER NOT NULL
  );
  CREATE INDEX family_lookup_log_device_ts ON family_lookup_log(device_id, ts);

  CREATE TABLE family_relay_log (
    from_device TEXT NOT NULL,
    to_device TEXT NOT NULL,
    kind TEXT NOT NULL CHECK (kind IN ('loc','req','resp')),
    ts INTEGER NOT NULL
  );
  CREATE INDEX family_relay_log_from_ts ON family_relay_log(from_device, ts);
  CREATE INDEX family_relay_log_to_ts ON family_relay_log(to_device, ts);

  CREATE TABLE family_idempotency (
    device_id TEXT NOT NULL,
    key TEXT NOT NULL,
    response TEXT NOT NULL,
    ts INTEGER NOT NULL,
    PRIMARY KEY (device_id, key)
  );

  CREATE TABLE family_moved (
    device_id TEXT PRIMARY KEY,
    ts INTEGER NOT NULL
  );
  `,
];

export function openDb(file: string): DB {
  if (file !== ':memory:') mkdirSync(dirname(file), { recursive: true });
  const db = new Database(file);
  db.pragma('journal_mode = WAL');
  db.pragma('synchronous = NORMAL');
  db.pragma('foreign_keys = ON');
  db.pragma('busy_timeout = 5000');
  migrate(db);
  return db;
}

export const SCHEMA_VERSION = MIGRATIONS.length;

/** Applies migrations up to `target` (default: all). Exported for the migration test. */
export function migrate(db: DB, target = MIGRATIONS.length): void {
  const current = db.pragma('user_version', { simple: true }) as number;
  for (let v = current; v < target; v++) {
    db.transaction(() => {
      db.exec(MIGRATIONS[v]!);
      db.pragma(`user_version = ${v + 1}`);
    })();
  }
}
