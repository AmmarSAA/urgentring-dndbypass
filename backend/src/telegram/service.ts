import type { Logger } from 'pino';
import type { Config } from '../config.js';
import type { DB } from '../db.js';
import { randomCode, sha256Hex } from '../crypto.js';
import { ApiError } from '../errors.js';

export interface TelegramSender {
  sendLocation(chatId: string, lat: number, lng: number, other?: { horizontal_accuracy?: number }): Promise<unknown>;
  sendMessage(chatId: string, text: string): Promise<unknown>;
}

const CODE_TTL_MS = 15 * 60_000;
const MAX_CHATS = 3;
const MAX_CODES_PER_HOUR = 10;
const MAX_FAILS_PER_CHAT_HOUR = 5;

export type TelegramSendResult = { status: 'sent'; chats: number } | { status: 'skipped' | 'failed'; error: string };

export class TelegramService {
  private readonly failures = new Map<string, { n: number; since: number }>();
  sender: TelegramSender | null = null;

  constructor(
    private readonly db: DB,
    private readonly cfg: Config,
    private readonly log: Logger,
    private readonly now: () => number = Date.now,
  ) {}

  get enabled(): boolean {
    return this.cfg.TELEGRAM_MODE !== 'off' && this.sender !== null;
  }

  createLinkCode(deviceId: string): { code: string; deepLink: string; expiresAt: string } {
    if (!this.enabled) throw new ApiError(503, 'unavailable', 'Telegram is not configured on this server');
    const t = this.now();
    const recent = this.db.prepare('SELECT COUNT(*) AS n FROM telegram_codes WHERE device_id = ? AND created_at > ?').get(deviceId, t - 3_600_000) as {
      n: number;
    };
    if (recent.n >= MAX_CODES_PER_HOUR) throw new ApiError(429, 'rate_limited', 'Too many link codes; try again later');
    const code = randomCode(10);
    this.db.transaction(() => {
      // A new code invalidates older unused ones (rows kept for the hourly counter).
      this.db.prepare('UPDATE telegram_codes SET used_at = ? WHERE device_id = ? AND used_at IS NULL').run(t, deviceId);
      this.db
        .prepare('INSERT INTO telegram_codes (code_hash, device_id, created_at, expires_at) VALUES (?,?,?,?)')
        .run(sha256Hex(code), deviceId, t, t + CODE_TTL_MS);
    })();
    return {
      code,
      deepLink: `https://t.me/${this.cfg.TELEGRAM_BOT_USERNAME}?start=${code}`,
      expiresAt: new Date(t + CODE_TTL_MS).toISOString(),
    };
  }

  /** Handles /start <code> or /link <code>. Returns the reply text, or null to stay silent. */
  redeem(chatId: string, chatType: string, rawCode: string): string | null {
    const t = this.now();
    const f = this.failures.get(chatId);
    if (f && t - f.since < 3_600_000 && f.n >= MAX_FAILS_PER_CHAT_HOUR) return null;

    const code = rawCode.trim().toUpperCase();
    const row = /^[A-Z0-9]{10}$/.test(code)
      ? (this.db.prepare('SELECT * FROM telegram_codes WHERE code_hash = ?').get(sha256Hex(code)) as
          | { code_hash: string; device_id: string; expires_at: number; used_at: number | null }
          | undefined)
      : undefined;

    if (!row || row.used_at !== null || row.expires_at < t) {
      const cur = f && t - f.since < 3_600_000 ? f : { n: 0, since: t };
      cur.n++;
      this.failures.set(chatId, cur);
      return 'That link code is invalid or has expired. Create a new one in the Urgent Ring app.';
    }

    const count = this.db.prepare('SELECT COUNT(*) AS n FROM telegram_links WHERE device_id = ?').get(row.device_id) as { n: number };
    const already = this.db.prepare('SELECT 1 FROM telegram_links WHERE device_id = ? AND chat_id = ?').get(row.device_id, chatId);
    if (!already && count.n >= MAX_CHATS) {
      return `This Urgent Ring account already has ${MAX_CHATS} linked chats. Unlink one in the app first.`;
    }
    this.db.transaction(() => {
      this.db.prepare('UPDATE telegram_codes SET used_at = ? WHERE code_hash = ?').run(t, row.code_hash);
      this.db
        .prepare('INSERT OR IGNORE INTO telegram_links (device_id, chat_id, chat_type, created_at) VALUES (?,?,?,?)')
        .run(row.device_id, chatId, chatType, t);
    })();
    this.failures.delete(chatId);
    return 'Linked. When an urgent call is missed, Urgent Ring will send the location here. Send /unlink to stop.';
  }

  unlinkChat(chatId: string): number {
    return this.db.prepare('DELETE FROM telegram_links WHERE chat_id = ?').run(chatId).changes;
  }

  links(deviceId: string): { chatId: string; type: string }[] {
    const rows = this.db.prepare('SELECT chat_id, chat_type FROM telegram_links WHERE device_id = ? ORDER BY created_at').all(deviceId) as {
      chat_id: string;
      chat_type: string;
    }[];
    return rows.map((r) => ({ chatId: r.chat_id, type: r.chat_type }));
  }

  deleteLinks(deviceId: string, chatId?: string): void {
    if (chatId) this.db.prepare('DELETE FROM telegram_links WHERE device_id = ? AND chat_id = ?').run(deviceId, chatId);
    else this.db.prepare('DELETE FROM telegram_links WHERE device_id = ?').run(deviceId);
  }

  async send(deviceId: string, lat: number, lng: number, accuracyM: number | undefined, text: string): Promise<TelegramSendResult> {
    if (!this.enabled || !this.sender) return { status: 'skipped', error: 'no_route' };
    const chats = this.links(deviceId);
    if (!chats.length) return { status: 'skipped', error: 'telegram_not_linked' };
    let sent = 0;
    let transient = false;
    for (const c of chats) {
      try {
        await this.sender.sendLocation(c.chatId, lat, lng, accuracyM !== undefined ? { horizontal_accuracy: Math.min(1500, Math.round(accuracyM)) } : {});
        await this.sender.sendMessage(c.chatId, text);
        sent++;
      } catch (err) {
        const code = (err as { error_code?: number }).error_code;
        const desc = String((err as { description?: string }).description ?? '');
        if (code === 403 || (code === 400 && /chat not found|group chat was upgraded/i.test(desc))) {
          // Bot was blocked/kicked or chat no longer exists.
          this.deleteLinks(deviceId, c.chatId);
          this.log.info('telegram chat unreachable; link removed');
        } else {
          transient = true;
          this.log.warn({ tgCode: code }, 'telegram send failed');
        }
      }
    }
    if (sent > 0) return { status: 'sent', chats: sent };
    return { status: 'failed', error: transient ? 'transient' : 'telegram_not_linked' };
  }

  prune(): void {
    this.db.prepare('DELETE FROM telegram_codes WHERE expires_at < ?').run(this.now() - 3_600_000);
    const t = this.now();
    for (const [k, v] of this.failures) if (t - v.since > 3_600_000) this.failures.delete(k);
  }
}
