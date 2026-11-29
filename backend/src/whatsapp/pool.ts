import type { Logger } from 'pino';
import type { Config } from '../config.js';
import type { DB } from '../db.js';
import { maskPhone } from '../errors.js';
import type { OptOutService } from '../services/optout.js';
import { WaSession, type LocationPayload, type SessionDeps, type SessionStatus, type WaSendOutcome } from './session.js';

export type PoolOutcome = WaSendOutcome | { ok: false; error: 'pool_unavailable' | 'no_route' | 'shutting_down' | 'cancelled' };

interface Job {
  deviceId: string | null;
  to: string;
  /** null: a text-only message (family verification code). */
  loc: LocationPayload | null;
  text: string;
  enqueuedAt: number;
  attempts: number;
  /** Set when the device was wiped while this job was being dispatched: never retry it. */
  cancelled?: boolean;
  resolve: (o: PoolOutcome) => void;
}

export interface PoolNumberHealth {
  phone: string;
  status: SessionStatus;
  connectedSince: string | null;
  disconnects: number;
  sentTotal: number;
  failedTotal: number;
  lastSentAt: string | null;
  lastError: string | null;
  window: { minute: number; hour: number; day: number };
  busy: boolean;
}

const RESTORABLE: SessionStatus[] = ['open', 'connecting', 'closed'];

export class PoolManager {
  private readonly sessions = new Map<string, WaSession>();
  private readonly nextAllowedAt = new Map<string, number>();
  private readonly busy = new Set<string>();
  private readonly queue: Job[] = [];
  private readonly dispatching = new Set<Job>();
  private pumpTimer: NodeJS.Timeout | null = null;
  private pumpAt = 0;
  private closed = false;
  private readonly lastPicked = new Map<string, number>();

  constructor(
    private readonly db: DB,
    private readonly cfg: Config,
    private readonly deps: SessionDeps,
    private readonly optout: OptOutService,
    private readonly log: Logger,
    private readonly now: () => number = Date.now,
  ) {}

  static keyFor(e164: string): string {
    return `pool:${e164}`;
  }

  /** Restore pool sessions that have stored creds. Staggered to avoid a connection burst. */
  async restore(staggerMs = 1500): Promise<void> {
    const rows = this.db.prepare("SELECT key, status FROM wa_sessions WHERE kind = 'pool'").all() as { key: string; status: SessionStatus }[];
    let i = 0;
    for (const r of rows) {
      if (r.status === 'pairing' && !this.sessions.has(r.key)) {
        // The server stopped mid-pairing: that code is dead. The operator must run `pool add` again.
        this.deps.auth.wipe(r.key);
        this.db.prepare("UPDATE wa_sessions SET status = 'expired', updated_at = ? WHERE key = ?").run(this.now(), r.key);
        continue;
      }
      if (!RESTORABLE.includes(r.status) || !this.deps.auth.hasCreds(r.key)) continue;
      const s = this.attach(r.key, 'connecting');
      setTimeout(() => s.start(), staggerMs * i++).unref?.();
    }
  }

  /** Begins linking a new pool number; returns the pairing code for the operator. */
  async add(e164: string): Promise<string> {
    const key = PoolManager.keyFor(e164);
    const existing = this.sessions.get(key);
    if (existing && (existing.status === 'open' || existing.status === 'connecting')) {
      throw new Error('number is already in the pool');
    }
    existing?.stop();
    const ts = this.now();
    this.db
      .prepare(
        `INSERT INTO wa_sessions (key, kind, phone, phone_masked, status, created_at, updated_at) VALUES (?, 'pool', ?, ?, 'pairing', ?, ?)
         ON CONFLICT(key) DO UPDATE SET status='pairing', last_error=NULL, updated_at=excluded.updated_at`,
      )
      .run(key, e164, maskPhone(e164), ts, ts);
    const s = this.attach(key, 'pairing');
    return s.startPairing(e164);
  }

  async remove(e164: string): Promise<boolean> {
    const key = PoolManager.keyFor(e164);
    const s = this.sessions.get(key);
    if (s) await s.logout();
    else this.deps.auth.wipe(key);
    this.sessions.delete(key);
    this.nextAllowedAt.delete(key);
    const r = this.db.prepare('DELETE FROM wa_sessions WHERE key = ?').run(key);
    this.db.prepare('DELETE FROM pool_sends WHERE session_key = ?').run(key);
    return r.changes > 0 || !!s;
  }

  /** True if at least one pool number exists (open or recovering), i.e. waiting can help. */
  get hasCapacity(): boolean {
    for (const s of this.sessions.values()) if (s.status === 'open' || s.status === 'connecting') return true;
    return false;
  }

  get queueLength(): number {
    return this.queue.length;
  }

  /** Text-only send through the pool, with the same pacing and window counters as locations. */
  enqueueText(to: string, text: string, deviceId: string | null = null): Promise<PoolOutcome> {
    return this.enqueue(to, null, text, deviceId);
  }

  enqueue(to: string, loc: LocationPayload | null, text: string, deviceId: string | null = null): Promise<PoolOutcome> {
    if (this.closed) return Promise.resolve({ ok: false, error: 'shutting_down' });
    if (!this.hasCapacity) return Promise.resolve({ ok: false, error: this.sessions.size ? 'pool_unavailable' : 'no_route' });
    if (this.queue.length >= this.cfg.POOL_QUEUE_MAX) return Promise.resolve({ ok: false, error: 'pool_unavailable' });
    return new Promise((resolve) => {
      this.queue.push({ deviceId, to, loc, text, enqueuedAt: this.now(), attempts: 0, resolve });
      this.schedulePump(0);
    });
  }

  /**
   * DELETE /v1/devices/me: drops a device's jobs that have not been dispatched yet, and marks
   * jobs that are on the wire right now so they are not retried.
   */
  cancelFor(deviceId: string): number {
    let n = 0;
    for (const j of this.dispatching) if (j.deviceId === deviceId) j.cancelled = true;
    for (let i = this.queue.length - 1; i >= 0; i--) {
      const j = this.queue[i]!;
      if (j.deviceId !== deviceId) continue;
      this.queue.splice(i, 1);
      j.resolve({ ok: false, error: 'cancelled' });
      n++;
    }
    return n;
  }

  health(): PoolNumberHealth[] {
    const rows = this.db.prepare("SELECT * FROM wa_sessions WHERE kind = 'pool' ORDER BY created_at").all() as any[];
    return rows.map((r) => ({
      phone: r.phone,
      status: (this.sessions.get(r.key)?.status ?? r.status) as SessionStatus,
      connectedSince: r.connected_since ? new Date(r.connected_since).toISOString() : null,
      disconnects: r.disconnects,
      sentTotal: r.sent_total,
      failedTotal: r.failed_total,
      lastSentAt: r.last_sent_at ? new Date(r.last_sent_at).toISOString() : null,
      lastError: r.last_error,
      window: this.windows(r.key),
      busy: this.busy.has(r.key),
    }));
  }

  status(e164: string): SessionStatus | null {
    const key = PoolManager.keyFor(e164);
    const s = this.sessions.get(key);
    if (s) return s.status;
    const row = this.db.prepare('SELECT status FROM wa_sessions WHERE key = ?').get(key) as { status: SessionStatus } | undefined;
    if (row?.status === 'pairing') return 'expired'; // no live session: the pairing died with a restart
    return row?.status ?? null;
  }

  stop(): void {
    this.closed = true;
    if (this.pumpTimer) clearTimeout(this.pumpTimer);
    for (const j of this.queue.splice(0)) j.resolve({ ok: false, error: 'shutting_down' });
    for (const s of this.sessions.values()) s.stop();
  }

  prune(): void {
    this.db.prepare('DELETE FROM pool_sends WHERE ts < ?').run(this.now() - 86_400_000);
  }

  // ---- internals ----

  private attach(key: string, initial: SessionStatus): WaSession {
    const s = new WaSession(key, this.deps, initial);
    this.sessions.set(key, s);
    s.on('status', (st: SessionStatus) => {
      if (st === 'open') this.schedulePump(0);
      if (st === 'logged_out' || st === 'banned') {
        this.log.error({ pool: maskPhone(key.slice(5)), status: st }, 'pool number removed from rotation');
      }
    });
    s.on('keyword', (k: { from: string; keyword: 'STOP' | 'START'; reply: (t: string) => Promise<void> }) => {
      if (k.keyword === 'STOP') {
        this.optout.block(k.from, 'pool');
        void k.reply('You will no longer receive Urgent Ring messages. Reply START to undo.').catch(() => undefined);
      } else {
        this.optout.unblock(k.from);
        void k.reply('Urgent Ring messages re-enabled. Reply STOP to opt out.').catch(() => undefined);
      }
    });
    return s;
  }

  private windows(key: string) {
    const t = this.now();
    const row = this.db
      .prepare(
        `SELECT
           SUM(CASE WHEN ts > ? THEN 1 ELSE 0 END) AS minute,
           SUM(CASE WHEN ts > ? THEN 1 ELSE 0 END) AS hour,
           COUNT(*) AS day
         FROM pool_sends WHERE session_key = ? AND ts > ?`,
      )
      .get(t - 60_000, t - 3_600_000, key, t - 86_400_000) as { minute: number | null; hour: number | null; day: number };
    return { minute: row.minute ?? 0, hour: row.hour ?? 0, day: row.day };
  }

  /** Picks an available number (under limits, paced, idle); returns key or the ms until one may free up. */
  private pick(exclude: Set<string>): { key: string } | { waitMs: number } {
    const t = this.now();
    let best: { key: string; day: number; last: number } | null = null;
    let soonest = Infinity;
    for (const [key, s] of this.sessions) {
      if (!s.isOpen || exclude.has(key)) continue;
      if (this.busy.has(key)) {
        soonest = Math.min(soonest, 250);
        continue;
      }
      const w = this.windows(key);
      if (w.day >= this.cfg.POOL_LIMIT_PER_DAY) continue;
      if (w.hour >= this.cfg.POOL_LIMIT_PER_HOUR) {
        soonest = Math.min(soonest, 60_000);
        continue;
      }
      if (w.minute >= this.cfg.POOL_LIMIT_PER_MINUTE) {
        soonest = Math.min(soonest, 5_000);
        continue;
      }
      const next = this.nextAllowedAt.get(key) ?? 0;
      if (next > t) {
        soonest = Math.min(soonest, next - t);
        continue;
      }
      const last = this.lastPicked.get(key) ?? 0;
      if (!best || w.day < best.day || (w.day === best.day && last < best.last)) best = { key, day: w.day, last };
    }
    if (best) return { key: best.key };
    return { waitMs: Number.isFinite(soonest) ? Math.max(50, soonest) : 1_000 };
  }

  private schedulePump(ms: number): void {
    if (this.closed) return;
    const at = this.now() + ms;
    if (this.pumpTimer) {
      if (this.pumpAt <= at) return; // an earlier pump is already scheduled
      clearTimeout(this.pumpTimer);
    }
    this.pumpAt = at;
    this.pumpTimer = setTimeout(() => {
      this.pumpTimer = null;
      this.pump();
    }, ms);
    this.pumpTimer.unref?.();
  }

  private pump(): void {
    const t = this.now();
    // Expire stale jobs.
    for (let i = this.queue.length - 1; i >= 0; i--) {
      const j = this.queue[i]!;
      if (t - j.enqueuedAt > this.cfg.POOL_QUEUE_MAX_WAIT_MS) {
        this.queue.splice(i, 1);
        j.resolve({ ok: false, error: 'pool_unavailable' });
      }
    }
    if (!this.hasCapacity) {
      for (const j of this.queue.splice(0)) j.resolve({ ok: false, error: 'pool_unavailable' });
      return;
    }
    while (this.queue.length) {
      const choice = this.pick(new Set());
      if ('waitMs' in choice) {
        this.schedulePump(choice.waitMs);
        return;
      }
      const job = this.queue.shift()!;
      this.dispatch(choice.key, job);
    }
  }

  private dispatch(key: string, job: Job): void {
    const s = this.sessions.get(key)!;
    const t = this.now();
    this.busy.add(key);
    this.lastPicked.set(key, t);
    this.nextAllowedAt.set(key, t + this.cfg.POOL_MIN_GAP_MS + Math.floor(Math.random() * (this.cfg.POOL_JITTER_MS + 1)));
    const slot = Number(this.db.prepare('INSERT INTO pool_sends (session_key, ts) VALUES (?, ?)').run(key, t).lastInsertRowid);
    this.dispatching.add(job);
    (job.loc ? s.send(job.to, job.loc, job.text) : s.sendText(job.to, job.text))
      .then((outcome) => {
        // Nothing was sent: give the number its window slot back (the min-gap pacing still applies,
        // and the device is charged in send_log, capped by DEVICE_NOT_ON_WA_PER_DAY).
        if (!outcome.ok && outcome.error === 'not_on_whatsapp') this.db.prepare('DELETE FROM pool_sends WHERE rowid = ?').run(slot);
        if (!outcome.ok && outcome.error === 'transient') {
          if (this.closed) return job.resolve({ ok: false, error: 'shutting_down' });
          if (job.cancelled) return job.resolve({ ok: false, error: 'cancelled' });
        }
        // Only retry when nothing was delivered ('transient'); a partial send is final.
        if (!outcome.ok && outcome.error === 'transient' && job.attempts < 1) {
          job.attempts++;
          this.queue.unshift(job);
          return;
        }
        job.resolve(outcome);
      })
      .catch(() => job.resolve({ ok: false, error: 'transient' }))
      .finally(() => {
        this.dispatching.delete(job);
        this.busy.delete(key);
        this.schedulePump(0);
      });
  }
}
