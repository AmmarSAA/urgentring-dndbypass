import type { Logger } from 'pino';
import type { Config } from '../config.js';
import type { DB } from '../db.js';
import { ApiError, maskPhone } from '../errors.js';
import type { OptOutService } from '../services/optout.js';
import { WaSession, type SessionDeps, type SessionStatus } from './session.js';

const ACTIVE: SessionStatus[] = ['pairing', 'connecting', 'open'];
const RESTORABLE: SessionStatus[] = ['open', 'connecting', 'closed'];

/** Pro feature: the user's own WhatsApp linked as a companion device via pairing code. */
export class UserLinkManager {
  private readonly sessions = new Map<string, WaSession>();

  constructor(
    private readonly db: DB,
    private readonly cfg: Config,
    private readonly deps: SessionDeps,
    private readonly optout: OptOutService,
    private readonly log: Logger,
  ) {}

  static keyFor(deviceId: string): string {
    return `user:${deviceId}`;
  }

  async restore(staggerMs = 1500): Promise<void> {
    const rows = this.db.prepare("SELECT key, device_id, status FROM wa_sessions WHERE kind = 'user'").all() as {
      key: string;
      device_id: string;
      status: SessionStatus;
    }[];
    let i = 0;
    for (const r of rows) {
      if (r.status === 'pairing' && !this.sessions.has(r.device_id)) {
        // The server stopped mid-pairing: the code is dead. Mark expired so the client can re-link.
        this.deps.auth.wipe(r.key);
        this.db.prepare("UPDATE wa_sessions SET status = 'expired', updated_at = ? WHERE key = ?").run(Date.now(), r.key);
        continue;
      }
      if (!RESTORABLE.includes(r.status) || !this.deps.auth.hasCreds(r.key)) continue;
      const s = this.attach(r.device_id, 'connecting');
      setTimeout(() => s.start(), staggerMs * i++).unref?.();
    }
  }

  async link(deviceId: string, phoneE164: string): Promise<{ pairingCode: string; expiresInSec: number }> {
    const key = UserLinkManager.keyFor(deviceId);
    const current = this.statusOf(deviceId);
    if (ACTIVE.includes(current.status as SessionStatus)) {
      throw new ApiError(409, 'conflict', 'A WhatsApp link already exists or is in progress; DELETE it first');
    }
    const activeCount = [...this.sessions.values()].filter((s) => ACTIVE.includes(s.status)).length;
    if (activeCount >= this.cfg.USER_WA_MAX_SESSIONS) {
      throw new ApiError(503, 'unavailable', 'Own-number linking is at capacity on this server; try again later');
    }
    this.sessions.get(deviceId)?.stop();
    const ts = Date.now();
    this.db
      .prepare(
        `INSERT INTO wa_sessions (key, kind, device_id, phone, phone_masked, status, created_at, updated_at)
         VALUES (?, 'user', ?, NULL, ?, 'pairing', ?, ?)
         ON CONFLICT(key) DO UPDATE SET status='pairing', phone_masked=excluded.phone_masked, last_error=NULL,
           tier_lapsed_since=NULL, updated_at=excluded.updated_at`,
      )
      .run(key, deviceId, maskPhone(phoneE164), ts, ts);
    const s = this.attach(deviceId, 'pairing');
    try {
      const started = Date.now();
      const pairingCode = await s.startPairing(phoneE164);
      // The pairing timer started before the code was issued: report what is actually left.
      const leftMs = this.cfg.WA_PAIRING_TIMEOUT_MS - (Date.now() - started);
      return { pairingCode, expiresInSec: Math.max(0, Math.floor(leftMs / 1000)) };
    } catch (err) {
      s.stop();
      this.deps.auth.wipe(key);
      this.db.prepare("UPDATE wa_sessions SET status = 'expired' WHERE key = ?").run(key);
      this.log.warn({ err: (err as Error).message }, 'user pairing failed');
      throw new ApiError(502, 'upstream_error', 'Could not get a pairing code from WhatsApp; try again');
    }
  }

  statusOf(deviceId: string): { status: SessionStatus | 'none'; phoneMasked: string | null } {
    const row = this.db.prepare('SELECT status, phone_masked FROM wa_sessions WHERE key = ?').get(UserLinkManager.keyFor(deviceId)) as
      | { status: SessionStatus; phone_masked: string }
      | undefined;
    if (!row) return { status: 'none', phoneMasked: null };
    const live = this.sessions.get(deviceId)?.status;
    // A 'pairing' row with no live session is left over from a restart: that pairing is dead.
    const stored = row.status === 'pairing' ? 'expired' : row.status;
    return { status: live ?? stored, phoneMasked: row.phone_masked };
  }

  /** Open session for sending, or undefined. */
  openSession(deviceId: string): WaSession | undefined {
    const s = this.sessions.get(deviceId);
    return s?.isOpen ? s : undefined;
  }

  async unlink(deviceId: string): Promise<void> {
    const key = UserLinkManager.keyFor(deviceId);
    const s = this.sessions.get(deviceId);
    if (s) await s.logout();
    this.sessions.delete(deviceId);
    this.deps.auth.wipe(key);
    this.db.prepare('DELETE FROM wa_sessions WHERE key = ?').run(key);
  }

  /** Unlinks sessions whose device has not had Pro for `graceMs`. */
  async enforceTier(isPro: (deviceId: string) => boolean, graceMs = 30 * 86_400_000): Promise<void> {
    const rows = this.db.prepare("SELECT device_id, tier_lapsed_since FROM wa_sessions WHERE kind = 'user'").all() as {
      device_id: string;
      tier_lapsed_since: number | null;
    }[];
    const t = Date.now();
    for (const r of rows) {
      const key = UserLinkManager.keyFor(r.device_id);
      if (isPro(r.device_id)) {
        if (r.tier_lapsed_since) this.db.prepare('UPDATE wa_sessions SET tier_lapsed_since = NULL WHERE key = ?').run(key);
      } else if (!r.tier_lapsed_since) {
        this.db.prepare('UPDATE wa_sessions SET tier_lapsed_since = ? WHERE key = ?').run(t, key);
      } else if (t - r.tier_lapsed_since > graceMs) {
        await this.unlink(r.device_id);
      }
    }
  }

  stop(): void {
    for (const s of this.sessions.values()) s.stop();
  }

  private attach(deviceId: string, initial: SessionStatus): WaSession {
    const s = new WaSession(UserLinkManager.keyFor(deviceId), this.deps, initial);
    this.sessions.set(deviceId, s);
    s.on('keyword', (k: { from: string; keyword: 'STOP' | 'START' }) => {
      // Messages on a user's own account: only STOP/START from people this device messaged recently.
      if (k.keyword === 'STOP') this.optout.blockForDevice(deviceId, k.from);
      else this.optout.unblockForDevice(deviceId, k.from);
    });
    return s;
  }
}
