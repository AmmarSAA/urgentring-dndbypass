import { randomBytes } from 'node:crypto';
import type { Logger } from 'pino';
import type { Config } from '../../config.js';
import { ApiError } from '../../errors.js';
import { HOUR, type FamilyStore, type IdentityRow } from './store.js';

// ---------- envelope (FAMILY_V2.md section 6.2) ----------

export const ENVELOPE_VERSION = 0x02;
export const ENVELOPE_SUITES = new Set([0x01]);
export const ENVELOPE_HEADER_LEN = 78;
export const ENVELOPE_MIN_LEN = ENVELOPE_HEADER_LEN + 16;
export const ENVELOPE_MAX_CHARS = 2048;

export interface EnvelopeHeader {
  version: number;
  suite: number;
  senderKeyId: string;
  recipientKeyId: string;
}

/** Parses and checks only the fixed header. The server never decrypts. */
export function parseEnvelope(b64: unknown): { header: EnvelopeHeader; bytes: Buffer } {
  const bad = (msg: string) => new ApiError(400, 'envelope_invalid', msg);
  if (typeof b64 !== 'string' || !b64.length) throw bad('envelope is required');
  if (b64.length > ENVELOPE_MAX_CHARS) throw bad(`envelope is longer than ${ENVELOPE_MAX_CHARS} characters`);
  if (!/^[A-Za-z0-9_-]+$/.test(b64)) throw bad('envelope must be unpadded base64url');
  const bytes = Buffer.from(b64, 'base64url');
  if (bytes.toString('base64url') !== b64) throw bad('envelope must be canonical base64url');
  if (bytes.length < ENVELOPE_MIN_LEN) throw bad('envelope is too short');
  if (bytes[0] !== ENVELOPE_VERSION || !ENVELOPE_SUITES.has(bytes[1]!)) throw bad('unknown envelope version or suite');
  return {
    bytes,
    header: {
      version: bytes[0]!,
      suite: bytes[1]!,
      senderKeyId: bytes.subarray(2, 18).toString('base64url'),
      recipientKeyId: bytes.subarray(18, 34).toString('base64url'),
    },
  };
}

// ---------- ntfy ----------

export interface NtfyPublisher {
  /** POSTs `body` to `{server}/{topic}`. Resolves true on a 2xx answer. */
  publish(server: string, topic: string, body: string): Promise<boolean>;
}

export type NtfyFetch = (
  url: string,
  init: { method: string; headers: Record<string, string>; body: string },
) => Promise<{ ok: boolean; status: number }>;

export class HttpNtfyPublisher implements NtfyPublisher {
  constructor(private readonly cfg: Config, private readonly fetchImpl: NtfyFetch, private readonly log: Logger) {}

  async publish(server: string, topic: string, body: string): Promise<boolean> {
    const headers: Record<string, string> = { 'Content-Type': 'text/plain', Cache: 'yes' };
    // The token belongs to our own ntfy: never send it to the server of an older inbox (e.g. ntfy.sh).
    if (this.cfg.FAMILY_NTFY_TOKEN && server === this.cfg.FAMILY_NTFY_SERVER) headers.Authorization = `Bearer ${this.cfg.FAMILY_NTFY_TOKEN}`;
    if (/^https:\/\/ntfy\.sh$/i.test(server)) headers.Firebase = 'no';
    // Same ntfy, reached directly (e.g. over the docker network) rather than through the public URL.
    const base = this.cfg.FAMILY_NTFY_PUBLISH_URL && server === this.cfg.FAMILY_NTFY_SERVER ? this.cfg.FAMILY_NTFY_PUBLISH_URL : server;
    for (let attempt = 0; attempt < 2; attempt++) {
      if (attempt) await new Promise((r) => setTimeout(r, this.cfg.FAMILY_NTFY_RETRY_MS));
      try {
        const res = await withTimeout(this.fetchImpl(`${base}/${topic}`, { method: 'POST', headers, body }), this.cfg.FAMILY_NTFY_TIMEOUT_MS);
        if (res.ok) return true;
        this.log.warn({ status: res.status }, 'ntfy publish rejected');
        if (res.status < 500) return false;
      } catch (err) {
        this.log.warn({ err: (err as Error).message?.slice(0, 120) }, 'ntfy publish failed');
      }
    }
    return false;
  }
}

function withTimeout<T>(p: Promise<T>, ms: number): Promise<T> {
  return new Promise((resolve, reject) => {
    const t = setTimeout(() => reject(new Error('timeout')), ms);
    t.unref?.();
    p.then(
      (v) => {
        clearTimeout(t);
        resolve(v);
      },
      (e) => {
        clearTimeout(t);
        reject(e);
      },
    );
  });
}

export type SysEvent = 'requests_changed' | 'number_moved';

export function envWrapper(id: string, ts: number, senderPublicKey: Buffer, envelope: string, requestId?: string): string {
  return JSON.stringify({
    v: 2,
    type: 'env',
    id,
    ts,
    spk: senderPublicKey.toString('base64url'),
    env: envelope,
    ...(requestId ? { rq: requestId } : {}),
  });
}

export function sysWrapper(event: SysEvent): string {
  return JSON.stringify({ v: 2, type: 'sys', event });
}

// ---------- relay service ----------

export const IDEM_KEY = /^[A-Za-z0-9_-]{8,64}$/;

export class RelayService {
  private readonly inflight = new Map<string, Promise<{ id: string }>>();

  constructor(
    private readonly cfg: Config,
    private readonly store: FamilyStore,
    private readonly ntfy: NtfyPublisher,
    private readonly log: Logger,
  ) {}

  /** Best-effort hint to a device's inbox. Never throws. */
  async hint(target: { server: string; topic: string } | IdentityRow | undefined, event: SysEvent): Promise<void> {
    if (!target) return;
    try {
      const t = 'device_id' in target ? { server: target.ntfy_server, topic: this.store.topicOf(target) } : target;
      await this.ntfy.publish(t.server, t.topic, sysWrapper(event));
    } catch (err) {
      this.log.warn({ err: (err as Error).message?.slice(0, 120) }, 'family hint failed');
    }
  }

  async hintDevices(deviceIds: string[], event: SysEvent): Promise<void> {
    await Promise.all(deviceIds.map((d) => this.hint(this.store.identityOf(d), event)));
  }

  /** Posts an envelope to `recipient`'s inbox, with the sender's public key from the database. */
  post(recipient: IdentityRow, sender: IdentityRow, id: string, envelope: string, requestId?: string): Promise<boolean> {
    return this.ntfy.publish(recipient.ntfy_server, this.store.topicOf(recipient), envWrapper(id, this.store.now(), sender.public_key, envelope, requestId));
  }

  /**
   * Header checks shared by relay, requests and responses: the sender key id must be the
   * caller's current key, and the recipient key id must equal `to` and be a current key.
   */
  checkHeader(me: IdentityRow, to: string, envelope: string): IdentityRow {
    const { header } = parseEnvelope(envelope);
    if (header.senderKeyId !== me.key_id) {
      throw new ApiError(409, 'key_mismatch', 'The envelope is not from your current key', { which: 'sender' });
    }
    if (header.recipientKeyId !== to) throw new ApiError(409, 'key_mismatch', 'Recipient key id does not match', { which: 'recipient' });
    const recipient = this.store.identityByKeyId(to);
    if (!recipient) throw new ApiError(409, 'key_mismatch', 'Recipient key id does not match', { which: 'recipient' });
    if (recipient.device_id === me.device_id) throw new ApiError(400, 'invalid_request', 'You cannot send to yourself');
    return recipient;
  }

  logRelay(from: string, to: string, kind: 'loc' | 'req' | 'resp'): void {
    this.store.db.prepare('INSERT INTO family_relay_log (from_device, to_device, kind, ts) VALUES (?,?,?,?)').run(from, to, kind, this.store.now());
  }

  /** Throws 429 when the inbound limit of the recipient's inbox is used up. */
  checkInbound(toDevice: string): void {
    const db = this.store.db;
    const t = this.store.now();
    const inbound = (db.prepare('SELECT COUNT(*) AS n, MIN(ts) AS first FROM family_relay_log WHERE to_device = ? AND ts > ?').get(toDevice, t - HOUR) as {
      n: number;
      first: number | null;
    });
    if (inbound.n >= this.cfg.FAMILY_INBOUND_PER_HOUR) {
      throw new ApiError(429, 'rate_limited', 'This person is receiving too many messages right now', { retryAfter: retryAfter(inbound.first, t) });
    }
  }

  async relay(deviceId: string, to: string, envelope: string, idempotencyKey: string): Promise<{ id: string }> {
    const me = this.store.requireVerified(deviceId);
    const ikey = `rly:${idempotencyKey}`;
    const prior = this.store.getIdempotent(deviceId, ikey) as { id: string } | undefined;
    if (prior) return prior;
    const k = `${deviceId}\0${ikey}`;
    const running = this.inflight.get(k);
    if (running) return running;
    const p = this.doRelay(me, to, envelope, ikey);
    this.inflight.set(k, p);
    try {
      return await p;
    } finally {
      this.inflight.delete(k);
    }
  }

  private async doRelay(me: IdentityRow, to: string, envelope: string, ikey: string): Promise<{ id: string }> {
    const recipient = this.checkHeader(me, to, envelope);
    const db = this.store.db;
    const t = this.store.now();
    const mine = db.prepare("SELECT COUNT(*) AS n, MIN(ts) AS first FROM family_relay_log WHERE from_device = ? AND kind = 'loc' AND ts > ?").get(me.device_id, t - HOUR) as {
      n: number;
      first: number | null;
    };
    if (mine.n >= this.cfg.FAMILY_RELAY_PER_HOUR) {
      throw new ApiError(429, 'rate_limited', 'Too many messages sent this hour', { retryAfter: retryAfter(mine.first, t) });
    }
    const pair = db
      .prepare("SELECT COUNT(*) AS n, MIN(ts) AS first FROM family_relay_log WHERE from_device = ? AND to_device = ? AND kind = 'loc' AND ts > ?")
      .get(me.device_id, recipient.device_id, t - HOUR) as { n: number; first: number | null };
    if (pair.n >= this.cfg.FAMILY_RELAY_PER_PAIR_PER_HOUR) {
      throw new ApiError(429, 'rate_limited', 'Too many messages to this person this hour', { retryAfter: retryAfter(pair.first, t) });
    }
    this.checkInbound(recipient.device_id);

    const id = `rly_${randomBytes(12).toString('base64url')}`;
    const response = { id };
    // A block is silent: the sender gets the same 202 and the same counters move, nothing is posted.
    if (!this.store.isBlocked(recipient.device_id, me.number_hmac)) {
      const ok = await this.post(recipient, me, id, envelope);
      if (!ok) throw new ApiError(502, 'upstream_error', 'Could not deliver the message right now; retry with the same idempotencyKey');
    }
    this.logRelay(me.device_id, recipient.device_id, 'loc');
    this.store.putIdempotent(me.device_id, ikey, response);
    return response;
  }
}

export function retryAfter(firstTs: number | null, now: number, windowMs = HOUR): number {
  return Math.max(1, Math.ceil(((firstTs ?? now) + windowMs - now) / 1000));
}
