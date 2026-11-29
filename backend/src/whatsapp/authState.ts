import { BufferJSON, initAuthCreds, proto, type AuthenticationCreds, type AuthenticationState, type SignalDataTypeMap } from '@whiskeysockets/baileys';
import type { Crypto } from '../crypto.js';
import type { DB } from '../db.js';

/**
 * Baileys auth state stored in SQLite, every item sealed with AES-256-GCM.
 * AAD = sessionKey + "\0" + itemKey so ciphertexts cannot be swapped between slots/sessions.
 */
export class EncryptedAuthStore {
  constructor(private readonly db: DB, private readonly crypto: Crypto) {}

  read(sessionKey: string, itemKey: string): unknown {
    const row = this.db.prepare('SELECT iv, tag, ct FROM wa_auth WHERE session_key = ? AND item_key = ?').get(sessionKey, itemKey) as
      | { iv: Buffer; tag: Buffer; ct: Buffer }
      | undefined;
    if (!row) return null;
    const plain = this.crypto.open(row, `${sessionKey}\0${itemKey}`);
    return JSON.parse(plain.toString('utf8'), BufferJSON.reviver);
  }

  write(sessionKey: string, itemKey: string, value: unknown): void {
    const plain = Buffer.from(JSON.stringify(value, BufferJSON.replacer), 'utf8');
    const s = this.crypto.seal(plain, `${sessionKey}\0${itemKey}`);
    this.db
      .prepare(
        `INSERT INTO wa_auth (session_key, item_key, iv, tag, ct) VALUES (?,?,?,?,?)
         ON CONFLICT(session_key, item_key) DO UPDATE SET iv=excluded.iv, tag=excluded.tag, ct=excluded.ct`,
      )
      .run(sessionKey, itemKey, s.iv, s.tag, s.ct);
  }

  remove(sessionKey: string, itemKey: string): void {
    this.db.prepare('DELETE FROM wa_auth WHERE session_key = ? AND item_key = ?').run(sessionKey, itemKey);
  }

  hasCreds(sessionKey: string): boolean {
    return !!this.db.prepare("SELECT 1 FROM wa_auth WHERE session_key = ? AND item_key = 'creds'").get(sessionKey);
  }

  wipe(sessionKey: string): void {
    this.db.prepare('DELETE FROM wa_auth WHERE session_key = ?').run(sessionKey);
  }

  load(sessionKey: string): { state: AuthenticationState; saveCreds: () => Promise<void> } {
    const creds = (this.read(sessionKey, 'creds') as AuthenticationCreds | null) ?? initAuthCreds();
    const state: AuthenticationState = {
      creds,
      keys: {
        get: async <T extends keyof SignalDataTypeMap>(type: T, ids: string[]) => {
          const out: { [id: string]: SignalDataTypeMap[T] } = {};
          for (const id of ids) {
            let value = this.read(sessionKey, `${type}-${id}`) as unknown;
            if (type === 'app-state-sync-key' && value) {
              value = proto.Message.AppStateSyncKeyData.fromObject(value as object);
            }
            if (value !== null && value !== undefined) out[id] = value as SignalDataTypeMap[T];
          }
          return out;
        },
        set: async (data) => {
          const tx = this.db.transaction(() => {
            for (const category of Object.keys(data) as (keyof SignalDataTypeMap)[]) {
              const entries = data[category] ?? {};
              for (const id of Object.keys(entries)) {
                const value = (entries as Record<string, unknown>)[id];
                const k = `${category}-${id}`;
                if (value) this.write(sessionKey, k, value);
                else this.remove(sessionKey, k);
              }
            }
          });
          tx();
        },
      },
    };
    return { state, saveCreds: async () => this.write(sessionKey, 'creds', creds) };
  }
}
