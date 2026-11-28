// Imports a Baileys multi-file auth folder (useMultiFileAuthState format) into the backend's
// encrypted session store as a shared-pool number. Local testing helper; prints no secrets.
// Usage: node scripts/import-baileys-auth.mjs "<auth folder>"   (run from backend/, with .env set)
import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { BufferJSON } from '@whiskeysockets/baileys';
import { openDb } from '../dist/db.js';
import { Crypto } from '../dist/crypto.js';
import { EncryptedAuthStore } from '../dist/whatsapp/authState.js';
import { maskPhone } from '../dist/errors.js';

const dir = process.argv[2];
if (!dir) { console.error('usage: import-baileys-auth.mjs <auth folder>'); process.exit(1); }

const read = (f) => JSON.parse(readFileSync(join(dir, f), 'utf8'), BufferJSON.reviver);
const creds = read('creds.json');
const user = String(creds?.me?.id ?? '').split(':')[0].split('@')[0];
if (!/^\d{7,15}$/.test(user)) { console.error('creds.json has no linked account (me.id missing)'); process.exit(1); }
const e164 = `+${user}`;
const key = `pool:${e164}`;

const db = openDb(join(process.env.DATA_DIR ?? './data', 'urgentring.db'));
const store = new EncryptedAuthStore(db, new Crypto(process.env.ENCRYPTION_KEY));
store.wipe(key);

let n = 0; let skipped = 0;
const tx = db.transaction(() => {
  store.write(key, 'creds', creds);
  for (const f of readdirSync(dir)) {
    if (f === 'creds.json' || !f.endsWith('.json')) continue;
    // useMultiFileAuthState names files "<category>-<id>.json" with "/" -> "__" and ":" -> "-".
    const item = f.slice(0, -5).replace(/__/g, '/');
    let value;
    try { value = read(f); } catch { skipped++; continue; } // blank/truncated file
    store.write(key, item, value);
    n++;
  }
  const ts = Date.now();
  db.prepare(
    `INSERT INTO wa_sessions (key, kind, phone, phone_masked, status, created_at, updated_at)
     VALUES (?, 'pool', ?, ?, 'closed', ?, ?)
     ON CONFLICT(key) DO UPDATE SET status='closed', last_error=NULL, updated_at=excluded.updated_at`,
  ).run(key, e164, maskPhone(e164), ts, ts);
});
tx();
console.log(`imported ${maskPhone(e164)}: creds + ${n} key files (${skipped} unreadable skipped), registered=${creds.registered}`);
