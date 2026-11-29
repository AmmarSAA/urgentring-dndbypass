import { EventEmitter } from 'node:events';
import type { Logger } from 'pino';
import { normalizeMessageContent, type AuthenticationState } from '@whiskeysockets/baileys';
import type { DB } from '../db.js';
import type { EncryptedAuthStore } from './authState.js';
import { parseOptKeyword } from '../services/message.js';
import { maskPhone } from '../errors.js';

/** Mirrors Baileys' DisconnectReason (kept local so tests need no socket). */
export const Disconnect = {
  loggedOut: 401,
  forbidden: 403,
  connectionReplaced: 440,
  restartRequired: 515,
  badSession: 500,
} as const;

/** The slice of a Baileys WASocket we use. Tests provide a fake. */
export interface WaSocketLike {
  ev: { on(event: string, listener: (arg: any) => void): void };
  authState: { creds: { registered?: boolean; me?: unknown } };
  requestPairingCode(phoneDigits: string): Promise<string>;
  onWhatsApp(...ids: string[]): Promise<{ jid: string; exists: boolean }[] | undefined>;
  sendMessage(jid: string, content: Record<string, unknown>): Promise<unknown>;
  logout(msg?: string): Promise<void>;
  end(err: Error | undefined): void;
}

export type SocketFactory = (opts: {
  auth: AuthenticationState;
  saveCreds: () => Promise<void>;
  /** Lifetime of the first QR/pairing window (Baileys `qrTimeout`); set only while pairing. */
  qrTimeoutMs?: number;
}) => WaSocketLike;

export type SessionStatus = 'pairing' | 'connecting' | 'open' | 'closed' | 'logged_out' | 'banned' | 'expired' | 'disabled';

export type WaSendError = 'not_on_whatsapp' | 'transient' | 'failed';
/**
 * `partial`: the native location was delivered but the follow-up text was not (even after one
 * retry). Callers must treat it as delivered and must not retry or fall back to another route,
 * which would send the location twice.
 */
export type WaSendOutcome = { ok: true; partial?: boolean } | { ok: false; error: WaSendError };

export interface LocationPayload {
  lat: number;
  lng: number;
  accuracyM?: number | undefined;
  name: string;
}

export interface SessionDeps {
  db: DB;
  auth: EncryptedAuthStore;
  factory: SocketFactory;
  log: Logger;
  reconnectBaseMs: number;
  reconnectMaxMs: number;
  pairingTimeoutMs: number;
  /** Delay before the single retry of the text part after the location went out. */
  textRetryMs?: number;
}

export interface IncomingKeyword {
  from: string; // E.164
  keyword: 'STOP' | 'START';
  reply: (text: string) => Promise<void>;
}

/**
 * One Baileys connection (a pool number or a Pro user's own number).
 * Events: 'status' (SessionStatus), 'pairingCode' (string), 'keyword' (IncomingKeyword).
 */
export class WaSession extends EventEmitter {
  status: SessionStatus;
  private sock: WaSocketLike | null = null;
  private stopped = false;
  private attempt = 0;
  private reconnectTimer: NodeJS.Timeout | null = null;
  private pairingTimer: NodeJS.Timeout | null = null;
  private pairingPhone: string | null = null;
  private pairingRequested = false;
  private creds: { registered?: boolean } | null = null;

  constructor(readonly key: string, private readonly deps: SessionDeps, initialStatus: SessionStatus = 'connecting') {
    super();
    this.status = initialStatus;
  }

  /** The session key for logs: pool keys carry the full phone number ("pool:+92…"), so mask it. */
  private get logKey(): string {
    return this.key.replace(/\+?\d{6,}/g, (n) => maskPhone(n));
  }

  get isOpen(): boolean {
    return this.status === 'open' && this.sock !== null;
  }

  /** Start with existing creds (restore on boot). */
  start(): void {
    this.stopped = false;
    this.connect();
  }

  /** Start a fresh link; resolves with the 8-char pairing code formatted XXXX-XXXX. */
  startPairing(phoneE164: string): Promise<string> {
    this.deps.auth.wipe(this.key);
    this.pairingPhone = phoneE164.replace(/\D/g, '');
    this.pairingRequested = false;
    this.stopped = false;
    this.setStatus('pairing');
    const codePromise = new Promise<string>((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error('pairing code not issued in time')), 30_000);
      this.once('pairingCode', (c: string) => {
        clearTimeout(timer);
        resolve(c);
      });
      this.once('pairingError', (e: Error) => {
        clearTimeout(timer);
        reject(e);
      });
    });
    if (this.pairingTimer) clearTimeout(this.pairingTimer);
    this.pairingTimer = setTimeout(() => {
      if (this.status === 'open') return;
      if (this.creds?.registered) {
        // The phone accepted the code and the link is registered; the socket is only restarting
        // (515 / reconnect backoff). Wiping now would throw away a completed link.
        this.deps.log.info({ session: this.logKey }, 'pairing window ended while reconnecting a registered link');
        this.pairingPhone = null;
        if (this.status === 'pairing') this.setStatus('connecting');
        return;
      }
      this.deps.log.info({ session: this.logKey }, 'pairing timed out');
      this.stopped = true;
      this.shutdownSocket();
      this.deps.auth.wipe(this.key);
      this.setStatus('expired');
      this.emit('pairingError', new Error('pairing timed out'));
    }, this.deps.pairingTimeoutMs);
    this.pairingTimer.unref?.();
    this.connect();
    return codePromise;
  }

  private connect(): void {
    if (this.stopped) return;
    const { state, saveCreds } = this.deps.auth.load(this.key);
    this.creds = state.creds;
    const sock = this.deps.factory({
      auth: state,
      saveCreds,
      ...(this.status === 'pairing' ? { qrTimeoutMs: this.deps.pairingTimeoutMs } : {}),
    });
    this.sock = sock;
    if (this.status !== 'pairing') this.setStatus('connecting');

    sock.ev.on('creds.update', () => {
      void saveCreds().catch((err) => this.deps.log.error({ session: this.logKey, err: (err as Error).message }, 'saveCreds failed'));
    });

    sock.ev.on('connection.update', (u: { connection?: string; qr?: string; lastDisconnect?: { error?: unknown } }) => {
      if (sock !== this.sock) return; // stale socket
      if (u.qr && this.pairingPhone && !state.creds.registered && !this.pairingRequested) {
        this.pairingRequested = true;
        sock
          .requestPairingCode(this.pairingPhone)
          .then((code) => {
            const c = code.replace(/[^A-Za-z0-9]/g, '').toUpperCase();
            this.emit('pairingCode', c.length === 8 ? `${c.slice(0, 4)}-${c.slice(4)}` : c);
          })
          .catch((err: Error) => this.emit('pairingError', err));
      }
      if (u.connection === 'open') {
        this.attempt = 0;
        this.pairingPhone = null;
        if (this.pairingTimer) clearTimeout(this.pairingTimer);
        this.pairingTimer = null;
        this.deps.db
          .prepare('UPDATE wa_sessions SET connected_since = ?, last_error = NULL WHERE key = ?')
          .run(Date.now(), this.key);
        this.setStatus('open');
      } else if (u.connection === 'close') {
        const code = statusCodeOf(u.lastDisconnect?.error);
        this.handleClose(code);
      }
    });

    sock.ev.on('messages.upsert', (up: { type?: string; messages?: any[] }) => {
      if (up.type !== 'notify' || !Array.isArray(up.messages)) return;
      for (const m of up.messages) this.handleIncoming(m);
    });
  }

  private handleClose(code: number | undefined): void {
    this.sock = null;
    this.deps.db.prepare('UPDATE wa_sessions SET disconnects = disconnects + 1, connected_since = NULL, last_error = ? WHERE key = ?').run(String(code ?? 'unknown'), this.key);
    if (this.stopped) return;
    if (code === Disconnect.loggedOut) {
      this.deps.log.warn({ session: this.logKey }, 'whatsapp session logged out; removed from rotation');
      this.cleanupTerminal('logged_out');
      return;
    }
    if (code === Disconnect.forbidden) {
      this.deps.log.error({ session: this.logKey }, 'whatsapp session forbidden (likely banned); removed from rotation');
      this.cleanupTerminal('banned');
      return;
    }
    if (code === Disconnect.connectionReplaced) {
      this.deps.log.warn({ session: this.logKey }, 'whatsapp connection replaced by another client; not reconnecting');
      this.setStatus('closed');
      return;
    }
    if (this.status === 'expired') return;
    if (this.status === 'pairing' && !this.creds?.registered) {
      // The socket died before the phone confirmed the code (QR refs ran out, network drop, ...).
      // requestPairingCode() already persisted creds.me, so reconnecting would make Baileys send a
      // *login* for an unregistered device and the held code is dead anyway: expire instead so the
      // client/operator can start a fresh link.
      this.deps.log.info({ session: this.logKey, code }, 'pairing interrupted before completion; expiring');
      this.stopped = true;
      this.shutdownSocket();
      this.deps.auth.wipe(this.key);
      this.setStatus('expired');
      this.emit('pairingError', new Error('pairing interrupted'));
      return;
    }
    if (code === Disconnect.restartRequired) {
      this.connect();
      return;
    }
    const base = Math.min(this.deps.reconnectMaxMs, this.deps.reconnectBaseMs * 2 ** this.attempt);
    const delay = Math.round(base * (0.7 + Math.random() * 0.6));
    this.attempt = Math.min(this.attempt + 1, 20);
    if (this.status !== 'pairing') this.setStatus('connecting');
    this.reconnectTimer = setTimeout(() => this.connect(), delay);
    this.reconnectTimer.unref?.();
  }

  private cleanupTerminal(status: SessionStatus): void {
    this.stopped = true;
    if (this.pairingTimer) clearTimeout(this.pairingTimer);
    this.deps.auth.wipe(this.key);
    this.setStatus(status);
  }

  private handleIncoming(m: any): void {
    try {
      const key = m?.key ?? {};
      if (key.fromMe) return;
      const jid = pnJid(key.remoteJid) ?? pnJid(key.remoteJidAlt);
      if (!jid) return;
      // Unwrap disappearing-message / view-once / edited wrappers before reading the text.
      const content = normalizeMessageContent(m.message) as { conversation?: string | null; extendedTextMessage?: { text?: string | null } | null } | undefined;
      const text: string | undefined = content?.conversation ?? content?.extendedTextMessage?.text ?? undefined;
      const keyword = parseOptKeyword(text);
      if (!keyword) return;
      const from = `+${jid.split('@')[0]!.split(':')[0]}`;
      this.emit('keyword', {
        from,
        keyword,
        reply: async (t: string) => {
          await this.sock?.sendMessage(jid, { text: t });
        },
      } satisfies IncomingKeyword);
    } catch {
      /* never let a malformed message crash the session */
    }
  }

  async send(toE164: string, loc: LocationPayload, text: string): Promise<WaSendOutcome> {
    const sock = this.sock;
    if (!sock || this.status !== 'open') return { ok: false, error: 'transient' };
    const digits = toE164.replace(/\D/g, '');
    let jid: string;
    try {
      const found = await sock.onWhatsApp(digits);
      const hit = found?.find((r) => r.exists);
      if (!hit) return { ok: false, error: 'not_on_whatsapp' };
      jid = pnJid(hit.jid) ?? `${digits}@s.whatsapp.net`;
      await sock.sendMessage(jid, {
        location: {
          degreesLatitude: loc.lat,
          degreesLongitude: loc.lng,
          ...(loc.accuracyM !== undefined ? { accuracyInMeters: Math.round(loc.accuracyM) } : {}),
          name: loc.name,
        },
      });
    } catch (err) {
      // Nothing was delivered: safe for the caller to retry or fall back.
      this.markFailed(err);
      return { ok: false, error: 'transient' };
    }
    // The location is out. From here on never report a retryable failure.
    let partial = false;
    try {
      await sock.sendMessage(jid, { text });
    } catch {
      await new Promise((r) => setTimeout(r, this.deps.textRetryMs ?? 1000));
      try {
        const again = this.sock ?? sock;
        await again.sendMessage(jid, { text });
      } catch (err) {
        partial = true;
        this.deps.log.warn({ session: this.logKey, err: (err as Error).message?.slice(0, 120) }, 'whatsapp text failed after location was sent');
      }
    }
    this.deps.db
      .prepare('UPDATE wa_sessions SET sent_total = sent_total + 1, last_sent_at = ? WHERE key = ?')
      .run(Date.now(), this.key);
    return partial ? { ok: true, partial: true } : { ok: true };
  }

  /**
   * Text-only message (family number-verification codes): `onWhatsApp` check first, no location.
   * Nothing is retried here; the caller decides.
   */
  async sendText(toE164: string, text: string): Promise<WaSendOutcome> {
    const sock = this.sock;
    if (!sock || this.status !== 'open') return { ok: false, error: 'transient' };
    const digits = toE164.replace(/\D/g, '');
    try {
      const found = await sock.onWhatsApp(digits);
      const hit = found?.find((r) => r.exists);
      if (!hit) return { ok: false, error: 'not_on_whatsapp' };
      await sock.sendMessage(pnJid(hit.jid) ?? `${digits}@s.whatsapp.net`, { text });
    } catch (err) {
      this.markFailed(err);
      return { ok: false, error: 'transient' };
    }
    this.deps.db
      .prepare('UPDATE wa_sessions SET sent_total = sent_total + 1, last_sent_at = ? WHERE key = ?')
      .run(Date.now(), this.key);
    return { ok: true };
  }

  private markFailed(err: unknown): void {
    this.deps.db.prepare('UPDATE wa_sessions SET failed_total = failed_total + 1, last_error = ? WHERE key = ?').run('send_error', this.key);
    this.deps.log.warn({ session: this.logKey, err: (err as Error).message?.slice(0, 120) }, 'whatsapp send failed');
  }

  /** Log out from WhatsApp (removes the linked device) and wipe stored auth. */
  async logout(): Promise<void> {
    this.stopped = true;
    const sock = this.sock;
    if (sock) {
      try {
        await Promise.race([sock.logout(), new Promise((r) => setTimeout(r, 5000))]);
      } catch {
        /* best effort */
      }
    }
    this.shutdownSocket();
    this.deps.auth.wipe(this.key);
  }

  /** Close the socket without logging out (graceful shutdown). */
  stop(): void {
    this.stopped = true;
    this.shutdownSocket();
    // Release anyone waiting for a pairing code (e.g. POST /v1/whatsapp/link during shutdown).
    if (this.status === 'pairing') this.emit('pairingError', new Error('session stopped'));
  }

  private shutdownSocket(): void {
    if (this.reconnectTimer) clearTimeout(this.reconnectTimer);
    if (this.pairingTimer) clearTimeout(this.pairingTimer);
    this.reconnectTimer = null;
    this.pairingTimer = null;
    const sock = this.sock;
    this.sock = null;
    try {
      sock?.end(undefined);
    } catch {
      /* ignore */
    }
  }

  private setStatus(s: SessionStatus): void {
    this.status = s;
    this.deps.db.prepare('UPDATE wa_sessions SET status = ?, updated_at = ? WHERE key = ?').run(s, Date.now(), this.key);
    this.emit('status', s);
  }
}

function statusCodeOf(err: unknown): number | undefined {
  const e = err as { output?: { statusCode?: number }; statusCode?: number } | undefined;
  return e?.output?.statusCode ?? e?.statusCode;
}

/** Returns a phone-number JID (user@s.whatsapp.net) or null for groups/LIDs/broadcasts. */
export function pnJid(jid: string | undefined | null): string | null {
  if (!jid || typeof jid !== 'string') return null;
  const [user, server] = jid.split('@');
  if (server !== 's.whatsapp.net' || !user) return null;
  const digits = user.split(':')[0]!;
  return /^\d{6,15}$/.test(digits) ? `${digits}@s.whatsapp.net` : null;
}
