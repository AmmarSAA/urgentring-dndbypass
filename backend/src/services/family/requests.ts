import { randomBytes } from 'node:crypto';
import type { Config } from '../../config.js';
import { ApiError } from '../../errors.js';
import { parseEnvelope, type RelayService } from './relay.js';
import { DAY, RESOLVED_REQUEST_TTL_MS, type FamilyStore, type RequestRow } from './store.js';

export type VisibleState = 'pending' | 'accepted' | 'declined' | 'expired' | 'cancelled';

export interface RequestView {
  requestId: string;
  dir: 'in' | 'out';
  state: VisibleState;
  peerKeyId: string;
  createdAt: string;
  expiresAt: string;
  envelope?: string;
  senderPublicKey?: string;
}

/**
 * Add-requests (FAMILY_V2.md sections 1.9 and 7). Declines and blocks are never reported to the
 * requester: their request looks pending until it expires. Requests made while blocked, in the
 * decline cooldown, or past the recipient's pending cap are stored as `suppressed` and never
 * delivered; the requester cannot tell them apart from a normal pending request.
 */
export class RequestService {
  constructor(private readonly cfg: Config, private readonly store: FamilyStore, private readonly relay: RelayService) {}

  /** What the requester sees for an outgoing request. */
  private outState(r: RequestRow, t: number): VisibleState {
    if (r.state === 'suppressed' || r.state === 'declined' || r.state === 'pending') return r.expires_at > t ? 'pending' : 'expired';
    return r.state;
  }

  private inState(r: RequestRow, t: number): VisibleState {
    if (r.state === 'pending' && r.expires_at <= t) return 'expired';
    return r.state as VisibleState;
  }

  async create(deviceId: string, to: string, envelope: string, idempotencyKey: string): Promise<{ requestId: string; expiresAt: string }> {
    const me = this.store.requireVerified(deviceId);
    const ikey = `req:${idempotencyKey}`;
    const prior = this.store.getIdempotent(deviceId, ikey) as { requestId: string; expiresAt: string } | undefined;
    if (prior) return prior;
    const recipient = this.relay.checkHeader(me, to, envelope);
    const db = this.store.db;
    const t = this.store.now();

    // One open request per pair, as the requester sees it (declined-but-unexpired counts too, so
    // a 409 vs 202 difference can't reveal a decline).
    const open = db
      .prepare(
        `SELECT 1 FROM family_requests WHERE from_number_hmac = ? AND to_number_hmac = ?
           AND state IN ('pending','suppressed','declined') AND expires_at > ? LIMIT 1`,
      )
      .get(me.number_hmac, recipient.number_hmac, t);
    if (open) throw new ApiError(409, 'request_exists', 'You already asked this person');

    const sentToday = db
      .prepare('SELECT COUNT(*) AS n, MIN(created_at) AS first FROM family_requests WHERE from_number_hmac = ? AND created_at > ?')
      .get(me.number_hmac, t - DAY) as { n: number; first: number | null };
    if (sentToday.n >= this.cfg.FAMILY_REQUESTS_PER_DAY) {
      throw new ApiError(429, 'rate_limited', 'Too many requests today', { retryAfter: Math.max(1, Math.ceil(((sentToday.first ?? t) + DAY - t) / 1000)) });
    }
    const unanswered = db
      .prepare(
        `SELECT COUNT(DISTINCT to_number_hmac) AS n FROM family_requests WHERE from_number_hmac = ?
           AND state IN ('pending','suppressed','declined') AND expires_at > ?`,
      )
      .get(me.number_hmac, t) as { n: number };
    if (unanswered.n >= this.cfg.FAMILY_REQUEST_MAX_UNANSWERED) {
      throw new ApiError(429, 'rate_limited', 'Wait until people answer your earlier requests', { retryAfter: 3600 });
    }

    const blocked = this.store.isBlocked(recipient.device_id, me.number_hmac);
    const cooling = db
      .prepare('SELECT 1 FROM family_pair_cooldowns WHERE from_number_hmac = ? AND to_number_hmac = ? AND until > ?')
      .get(me.number_hmac, recipient.number_hmac, t);
    const pendingIn = db
      .prepare("SELECT COUNT(*) AS n FROM family_requests WHERE to_device = ? AND state = 'pending' AND expires_at > ?")
      .get(recipient.device_id, t) as { n: number };
    const suppressed = blocked || !!cooling || pendingIn.n >= this.cfg.FAMILY_MAX_PENDING_IN;

    const id = `req_${randomBytes(12).toString('base64url')}`;
    const expiresAt = t + this.cfg.FAMILY_REQUEST_TTL_DAYS * DAY;
    db.prepare(
      `INSERT INTO family_requests (id, from_device, from_key_id, from_number_hmac, to_device, to_key_id, to_number_hmac, envelope, state, idem_key, created_at, expires_at)
       VALUES (?,?,?,?,?,?,?,?,?,?,?,?)`,
    ).run(
      id,
      me.device_id,
      me.key_id,
      me.number_hmac,
      recipient.device_id,
      recipient.key_id,
      recipient.number_hmac,
      suppressed ? null : Buffer.from(envelope, 'base64url'),
      suppressed ? 'suppressed' : 'pending',
      idempotencyKey,
      t,
      expiresAt,
    );
    if (!suppressed) {
      this.relay.logRelay(me.device_id, recipient.device_id, 'req');
      // Best effort: the envelope is stored, so the recipient can fetch it with GET /requests.
      void this.relay
        .post(recipient, me, id, envelope, id)
        .then(() => this.relay.hint(recipient, 'requests_changed'))
        .catch(() => undefined);
    }
    const response = { requestId: id, expiresAt: new Date(expiresAt).toISOString() };
    this.store.putIdempotent(deviceId, ikey, response);
    return response;
  }

  list(deviceId: string, dir?: 'in' | 'out'): { requests: RequestView[] } {
    this.store.requireVerified(deviceId);
    const db = this.store.db;
    const t = this.store.now();
    const out: RequestView[] = [];
    if (dir !== 'out') {
      const rows = db
        .prepare("SELECT * FROM family_requests WHERE to_device = ? AND state != 'suppressed' ORDER BY created_at DESC")
        .all(deviceId) as RequestRow[];
      for (const r of rows) {
        const state = this.inState(r, t);
        const v: RequestView = { requestId: r.id, dir: 'in', state, peerKeyId: r.from_key_id, createdAt: iso(r.created_at), expiresAt: iso(r.expires_at) };
        if (state === 'pending' && r.envelope) {
          const sender = this.store.identityOf(r.from_device);
          if (sender) {
            v.envelope = r.envelope.toString('base64url');
            v.senderPublicKey = sender.public_key.toString('base64url');
          }
        }
        out.push(v);
      }
    }
    if (dir !== 'in') {
      const rows = db.prepare('SELECT * FROM family_requests WHERE from_device = ? ORDER BY created_at DESC').all(deviceId) as RequestRow[];
      for (const r of rows) {
        out.push({ requestId: r.id, dir: 'out', state: this.outState(r, t), peerKeyId: r.to_key_id, createdAt: iso(r.created_at), expiresAt: iso(r.expires_at) });
      }
    }
    return { requests: out };
  }

  async respond(deviceId: string, requestId: string, decision: 'accept' | 'decline' | 'block', envelope?: string): Promise<{ requestId: string; state: 'accepted' | 'declined' }> {
    const me = this.store.requireVerified(deviceId);
    const db = this.store.db;
    const t = this.store.now();
    const r = db.prepare("SELECT * FROM family_requests WHERE id = ? AND to_device = ? AND state != 'suppressed'").get(requestId, deviceId) as
      | RequestRow
      | undefined;
    if (!r) throw new ApiError(404, 'not_found', 'Unknown request');
    if (r.state !== 'pending' || r.expires_at <= t) throw new ApiError(409, 'conflict', 'This request is no longer pending');
    const requester = this.store.identityOf(r.from_device);
    if (!requester || requester.number_hmac !== r.from_number_hmac) throw new ApiError(404, 'not_found', 'Unknown request');

    if (decision === 'accept') {
      if (!envelope) throw new ApiError(400, 'invalid_request', 'envelope is required to accept');
      const { header } = parseEnvelope(envelope);
      if (header.senderKeyId !== me.key_id) throw new ApiError(409, 'key_mismatch', 'The envelope is not from your current key', { which: 'sender' });
      if (header.recipientKeyId !== requester.key_id) {
        throw new ApiError(409, 'key_mismatch', 'Recipient key id does not match', { which: 'recipient' });
      }
      // Claim the row before the (slow) post, so a second accept, a decline or a block racing
      // this one can't also pass the pending check: an in-flight accept is a pending row with
      // resolved_at set. Released again if the post fails.
      const claimed = db
        .prepare("UPDATE family_requests SET resolved_at = ? WHERE id = ? AND state = 'pending' AND resolved_at IS NULL AND expires_at > ?")
        .run(t, r.id, t).changes;
      if (claimed !== 1) throw new ApiError(409, 'conflict', 'This request is no longer pending');
      let ok = false;
      try {
        ok = await this.relay.post(requester, me, `rly_${randomBytes(12).toString('base64url')}`, envelope, r.id);
      } finally {
        if (!ok) db.prepare("UPDATE family_requests SET resolved_at = NULL WHERE id = ? AND state = 'pending'").run(r.id);
      }
      if (!ok) throw new ApiError(502, 'upstream_error', 'Could not deliver the answer right now; try again');
      this.relay.logRelay(me.device_id, requester.device_id, 'resp');
      this.resolve(r.id, 'accepted');
      void this.relay.hint(requester, 'requests_changed');
      return { requestId: r.id, state: 'accepted' };
    }

    db.transaction(() => {
      // Only a pending row nobody is accepting right now (see the claim above).
      const changed = db
        .prepare("UPDATE family_requests SET state = 'declined', envelope = NULL, resolved_at = ? WHERE id = ? AND state = 'pending' AND resolved_at IS NULL")
        .run(this.store.now(), r.id).changes;
      if (changed !== 1) throw new ApiError(409, 'conflict', 'This request is no longer pending');
      db.prepare('INSERT OR REPLACE INTO family_pair_cooldowns (from_number_hmac, to_number_hmac, until) VALUES (?,?,?)').run(
        r.from_number_hmac,
        me.number_hmac,
        t + this.cfg.FAMILY_REQUEST_DECLINE_COOLDOWN_DAYS * DAY,
      );
      if (decision === 'block') this.addBlockHmac(deviceId, r.from_number_hmac);
    })();
    return { requestId: r.id, state: 'declined' };
  }

  cancel(deviceId: string, requestId: string): void {
    const r = this.store.db.prepare('SELECT * FROM family_requests WHERE id = ? AND from_device = ?').get(requestId, deviceId) as RequestRow | undefined;
    if (!r) throw new ApiError(404, 'not_found', 'Unknown request');
    if (this.outState(r, this.store.now()) !== 'pending') throw new ApiError(409, 'conflict', 'This request is no longer pending');
    // Not while the recipient's accept is being delivered (a pending row with resolved_at set).
    if (r.state === 'pending' && r.resolved_at != null) throw new ApiError(409, 'conflict', 'This request is no longer pending');
    this.resolve(r.id, 'cancelled');
    if (r.state === 'pending') void this.relay.hint(this.store.identityOf(r.to_device), 'requests_changed');
  }

  private resolve(id: string, state: 'accepted' | 'declined' | 'cancelled' | 'expired'): void {
    this.store.db.prepare('UPDATE family_requests SET state = ?, envelope = NULL, resolved_at = ? WHERE id = ?').run(state, this.store.now(), id);
  }

  // ---------- blocks ----------

  addBlock(deviceId: string, number: string): void {
    const n = (this.store.db.prepare('SELECT COUNT(*) AS n FROM family_blocks WHERE blocker_device = ?').get(deviceId) as { n: number }).n;
    const h = this.store.keys.numberHmac(number);
    if (n >= this.cfg.FAMILY_MAX_BLOCKS && !this.store.isBlocked(deviceId, h)) {
      throw new ApiError(429, 'rate_limited', 'Block list is full', { retryAfter: 86_400 });
    }
    this.store.db.transaction(() => {
      this.addBlockHmac(deviceId, h);
      // Pending requests from that number are declined silently.
      this.store.db
        .prepare(
          "UPDATE family_requests SET state = 'declined', envelope = NULL, resolved_at = ? WHERE to_device = ? AND from_number_hmac = ? AND state = 'pending' AND resolved_at IS NULL",
        )
        .run(this.store.now(), deviceId, h);
    })();
  }

  private addBlockHmac(deviceId: string, h: string): void {
    this.store.db.prepare('INSERT OR IGNORE INTO family_blocks (blocker_device, blocked_number_hmac, created_at) VALUES (?,?,?)').run(deviceId, h, this.store.now());
  }

  removeBlock(deviceId: string, number: string): void {
    this.store.db.prepare('DELETE FROM family_blocks WHERE blocker_device = ? AND blocked_number_hmac = ?').run(deviceId, this.store.keys.numberHmac(number));
  }

  blockCount(deviceId: string): { count: number } {
    return this.store.db.prepare('SELECT COUNT(*) AS count FROM family_blocks WHERE blocker_device = ?').get(deviceId) as { count: number };
  }

  /** Maintenance: expire open requests and drop old resolved rows. */
  prune(): void {
    const t = this.store.now();
    this.store.db
      .prepare(
        "UPDATE family_requests SET state = 'expired', envelope = NULL, resolved_at = ? WHERE state IN ('pending','suppressed') AND resolved_at IS NULL AND expires_at <= ?",
      )
      .run(t, t);
    // Declined rows must outlive their expiry so the requester keeps seeing "pending" until then.
    this.store.db
      .prepare('DELETE FROM family_requests WHERE resolved_at IS NOT NULL AND resolved_at < ? AND expires_at < ?')
      .run(t - RESOLVED_REQUEST_TTL_MS, t);
  }
}

function iso(ms: number): string {
  return new Date(ms).toISOString();
}
