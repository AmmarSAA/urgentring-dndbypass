import type { Logger } from 'pino';
import { parsePromoUntil, type Config } from '../config.js';
import type { DB } from '../db.js';
import { sha256Hex } from '../crypto.js';
import { ApiError, tierRank, type Tier } from '../errors.js';
import { PlayUpstreamError, type PlayApi, type SubscriptionPurchaseV2 } from '../billing/play.js';

export interface EntitlementRow {
  device_id: string;
  tier: Tier;
  product_id: string;
  token_hash: string;
  state: string;
  expiry_ms: number;
  auto_renewing: number;
  acknowledged: number;
  updated_at: number;
}

export interface EffectiveTier {
  /** What the device may use: the higher of its real entitlement and an active launch promo. */
  tier: Tier;
  /** Where `tier` comes from. expiresAt/productId/subscriptionState always describe the real entitlement. */
  tierSource: 'none' | 'subscription' | 'promo';
  expiresAt: string | null;
  productId: string | null;
  subscriptionState: string | null;
}

/** An active launch promo (FREE_PROMO_TIER / FREE_PROMO_UNTIL), as reported to the app. */
export interface Promo {
  tier: Exclude<Tier, 'free'>;
  /** ISO-8601 instant the promo ends (exclusive), or null for no end date. */
  until: string | null;
}

const ENTITLED_STATES = new Set([
  'SUBSCRIPTION_STATE_ACTIVE',
  'SUBSCRIPTION_STATE_IN_GRACE_PERIOD',
  'SUBSCRIPTION_STATE_CANCELED', // cancelled but paid until expiry
]);

export class EntitlementService {
  private readonly productTier: Map<string, Tier>;
  /** token hash -> until (ms): tokens Google recently said are invalid, to spare the Play API quota. */
  private readonly negative = new Map<string, number>();

  constructor(
    private readonly db: DB,
    private readonly cfg: Config,
    private readonly play: PlayApi | null,
    private readonly log: Logger,
    private readonly now: () => number = Date.now,
  ) {
    this.productTier = new Map<string, Tier>([
      [cfg.PLAY_PRODUCT_BASIC, 'basic'],
      [cfg.PLAY_PRODUCT_PRO, 'pro'],
    ]);
  }

  isKnownProduct(productId: string): boolean {
    return this.productTier.has(productId);
  }

  /**
   * The launch promo if it is on right now, else null. Read from the config on every call, so it
   * ends on time without a restart. Nothing is written to the entitlements table.
   */
  promo(): Promo | null {
    const tier = this.cfg.FREE_PROMO_TIER;
    if (tier === 'none') return null;
    const raw = this.cfg.FREE_PROMO_UNTIL;
    if (raw === undefined) return { tier, until: null };
    const untilMs = parsePromoUntil(raw);
    if (untilMs === null || untilMs <= this.now()) return null;
    return { tier, until: new Date(untilMs).toISOString() };
  }

  /** Effective tier: the real entitlement, raised to the promo tier while a promo is active. */
  get(deviceId: string): EffectiveTier {
    const real = this.real(deviceId);
    const promo = this.promo();
    if (promo && tierRank[promo.tier] > tierRank[real.tier]) return { ...real, tier: promo.tier, tierSource: 'promo' };
    return real;
  }

  /** The device's own (Play or operator-granted) entitlement, ignoring any promo. */
  private real(deviceId: string): EffectiveTier {
    const row = this.db.prepare('SELECT * FROM entitlements WHERE device_id = ?').get(deviceId) as EntitlementRow | undefined;
    if (!row) return { tier: 'free', tierSource: 'none', expiresAt: null, productId: null, subscriptionState: null };
    const active = ENTITLED_STATES.has(row.state) && row.expiry_ms > this.now();
    return {
      tier: active ? row.tier : 'free',
      tierSource: active ? 'subscription' : 'none',
      expiresAt: new Date(row.expiry_ms).toISOString(),
      productId: row.product_id,
      subscriptionState: row.state,
    };
  }

  tierOf(deviceId: string): Tier {
    return this.get(deviceId).tier;
  }

  /** Grants a tier without Google (operator testing via admin CLI). */
  grant(deviceId: string, tier: Exclude<Tier, 'free'>, days: number): void {
    const productId = tier === 'pro' ? this.cfg.PLAY_PRODUCT_PRO : this.cfg.PLAY_PRODUCT_BASIC;
    this.upsert(deviceId, {
      tier,
      productId,
      tokenHash: `manual:${deviceId}`,
      state: 'SUBSCRIPTION_STATE_ACTIVE',
      expiryMs: this.now() + days * 86_400_000,
      autoRenewing: false,
      acknowledged: true,
    });
  }

  /**
   * The key abuse limits are counted against: the entitlement (purchase-token hash) if the
   * device has one, else the device. A purchase moved to a new install keeps its counters.
   */
  subjectOf(deviceId: string): string {
    const row = this.db.prepare('SELECT token_hash FROM entitlements WHERE device_id = ?').get(deviceId) as { token_hash: string } | undefined;
    return row ? `ent:${row.token_hash}` : `dev:${deviceId}`;
  }

  async verify(deviceId: string, productId: string, purchaseToken: string, restore: boolean) {
    if (!this.play) throw new ApiError(503, 'unavailable', 'Billing verification is not configured on this server');
    if (!this.isKnownProduct(productId)) throw new ApiError(400, 'invalid_request', 'Unknown productId');

    const tokenHash = sha256Hex(purchaseToken);
    const neg = this.negative.get(tokenHash);
    if (neg !== undefined && neg > this.now()) {
      throw new ApiError(422, 'purchase_invalid', 'Google Play does not recognise this purchase');
    }

    const sub = await this.fetch(purchaseToken);
    if (!sub) {
      this.rememberInvalid(tokenHash);
      throw new ApiError(422, 'purchase_invalid', 'Google Play does not recognise this purchase');
    }
    if (sub.testPurchase && !this.cfg.PLAY_ALLOW_TEST_PURCHASES) {
      throw new ApiError(422, 'purchase_invalid', 'Test purchases are not accepted by this server');
    }

    const obf = sub.externalAccountIdentifiers?.obfuscatedExternalAccountId ?? undefined;
    const isPurchaser = obf === deviceId;
    if (obf && !isPurchaser && !restore) {
      throw new ApiError(422, 'purchase_mismatch', 'This purchase belongs to another installation; use restore');
    }

    // Checked before the Play acknowledge round-trip (to fail fast) and again inside the recording
    // transaction, so two concurrent restores of one purchase cannot both pass the move limits.
    const checkBinding = () => this.checkBinding(tokenHash, deviceId, restore, isPurchaser, !!obf);
    checkBinding();

    const parsed = this.parse(sub, productId);
    if (!parsed) throw new ApiError(422, 'purchase_invalid', 'Purchase does not contain an Urgent Ring subscription');

    let acknowledged = sub.acknowledgementState !== 'ACKNOWLEDGEMENT_STATE_PENDING';
    if (!acknowledged && ENTITLED_STATES.has(parsed.state)) {
      try {
        await this.play.acknowledge(parsed.productId, purchaseToken);
        acknowledged = true;
      } catch (err) {
        this.log.warn({ err: (err as Error).message }, 'play acknowledge failed; will retry on next verify');
      }
    }

    const newSubject = `ent:${tokenHash}`;
    this.db.transaction(() => {
      const isMove = checkBinding();
      // Counters follow the subscription: carry them over from the device's previous subject and
      // from an upgraded/downgraded (linked) purchase, so a new token never means fresh quotas.
      const previous = [this.subjectOf(deviceId)];
      if (sub.linkedPurchaseToken) {
        const linkedHash = sha256Hex(sub.linkedPurchaseToken);
        previous.push(`ent:${linkedHash}`);
        this.db.prepare('DELETE FROM entitlements WHERE token_hash = ?').run(linkedHash);
      }
      for (const old of previous) {
        if (old === newSubject) continue;
        this.db.prepare('UPDATE send_log SET subject = ? WHERE subject = ?').run(newSubject, old);
        this.db.prepare('UPDATE OR IGNORE subject_names SET subject = ? WHERE subject = ?').run(newSubject, old);
      }
      if (isMove) this.db.prepare('INSERT INTO entitlement_moves (token_hash, ts) VALUES (?, ?)').run(tokenHash, this.now());
      // One purchase serves one device at a time: move it.
      this.db.prepare('DELETE FROM entitlements WHERE token_hash = ? AND device_id != ?').run(tokenHash, deviceId);
      this.upsert(deviceId, { ...parsed, tokenHash, acknowledged });
    })();

    // Judge the purchase itself: a promo must not make an inactive subscription look valid.
    if (this.real(deviceId).tier === 'free') {
      throw new ApiError(422, 'purchase_invalid', 'Subscription is not active', { subscriptionState: parsed.state });
    }
    return { ...this.get(deviceId), acknowledged };
  }

  /**
   * Enforces who may bind the purchase and, for a move, the move limits. Returns whether binding
   * it to `deviceId` is a "move": handing it to an installation other than the one that bought it.
   */
  private checkBinding(tokenHash: string, deviceId: string, restore: boolean, isPurchaser: boolean, hasObf: boolean): boolean {
    const boundTo = this.db.prepare('SELECT device_id FROM entitlements WHERE token_hash = ?').get(tokenHash) as
      | { device_id: string }
      | undefined;
    const boundElsewhere = !!boundTo && boundTo.device_id !== deviceId;
    if (boundElsewhere && !restore && !isPurchaser) {
      throw new ApiError(422, 'purchase_mismatch', 'This purchase is active on another installation; use restore');
    }
    const isMove = !isPurchaser && (boundElsewhere || (hasObf && !boundTo));
    if (isMove) this.checkMoveAllowed(tokenHash, boundElsewhere ? boundTo!.device_id : null);
    return isMove;
  }

  /** Restore/move limits: N moves per day and per 30 days, and the old install must be idle. */
  private checkMoveAllowed(tokenHash: string, previousDeviceId: string | null): void {
    const t = this.now();
    const moves = this.db
      .prepare('SELECT SUM(CASE WHEN ts > ? THEN 1 ELSE 0 END) AS day, COUNT(*) AS month FROM entitlement_moves WHERE token_hash = ? AND ts > ?')
      .get(t - 86_400_000, tokenHash, t - 30 * 86_400_000) as { day: number | null; month: number };
    if ((moves.day ?? 0) >= this.cfg.ENTITLEMENT_MOVES_PER_DAY || moves.month >= this.cfg.ENTITLEMENT_MOVES_PER_30_DAYS) {
      throw new ApiError(429, 'restore_limited', 'This purchase was moved to another installation too recently; try again later', {
        retryAfter: 3600,
      });
    }
    if (previousDeviceId) {
      const prev = this.db.prepare('SELECT last_seen_at FROM devices WHERE id = ?').get(previousDeviceId) as { last_seen_at: number } | undefined;
      const idleFor = prev ? t - prev.last_seen_at : Infinity;
      if (idleFor < this.cfg.RESTORE_PREV_DEVICE_IDLE_MS) {
        const wait = Math.ceil((this.cfg.RESTORE_PREV_DEVICE_IDLE_MS - idleFor) / 1000);
        throw new ApiError(409, 'purchase_in_use', 'This purchase is in use on another installation that was active recently; try again later', {
          retryAfterSec: wait,
        });
      }
    }
  }

  private rememberInvalid(tokenHash: string): void {
    if (this.negative.size >= 10_000) {
      const t = this.now();
      for (const [k, v] of this.negative) if (v <= t) this.negative.delete(k);
      if (this.negative.size >= 10_000) this.negative.clear();
    }
    this.negative.set(tokenHash, this.now() + 5 * 60_000);
  }

  /** RTDN: re-fetch a known purchase token and update its entitlement. */
  async refreshByToken(purchaseToken: string): Promise<boolean> {
    const tokenHash = sha256Hex(purchaseToken);
    const row = this.db.prepare('SELECT * FROM entitlements WHERE token_hash = ?').get(tokenHash) as EntitlementRow | undefined;
    if (!row || !this.play) return false;
    const sub = await this.fetch(purchaseToken);
    if (!sub) {
      this.db.prepare('UPDATE entitlements SET state = ?, updated_at = ? WHERE token_hash = ?').run('SUBSCRIPTION_STATE_EXPIRED', this.now(), tokenHash);
      return true;
    }
    const parsed = this.parse(sub, row.product_id);
    if (!parsed) return false;
    let acknowledged = sub.acknowledgementState !== 'ACKNOWLEDGEMENT_STATE_PENDING';
    if (!acknowledged && ENTITLED_STATES.has(parsed.state)) {
      try {
        await this.play.acknowledge(parsed.productId, purchaseToken);
        acknowledged = true;
      } catch {
        /* retried next time */
      }
    }
    this.upsert(row.device_id, { ...parsed, tokenHash, acknowledged });
    return true;
  }

  revokeByToken(purchaseToken: string): boolean {
    const r = this.db
      .prepare('UPDATE entitlements SET state = ?, expiry_ms = ?, updated_at = ? WHERE token_hash = ?')
      .run('REVOKED', this.now(), this.now(), sha256Hex(purchaseToken));
    return r.changes > 0;
  }

  private async fetch(token: string): Promise<SubscriptionPurchaseV2 | null> {
    try {
      return await this.play!.getSubscriptionV2(token);
    } catch (err) {
      if (err instanceof PlayUpstreamError) throw new ApiError(502, 'upstream_error', 'Google Play verification failed, retry later');
      throw err;
    }
  }

  private parse(sub: SubscriptionPurchaseV2, preferredProduct: string) {
    const items = (sub.lineItems ?? []).filter((li) => li.productId && this.productTier.has(li.productId));
    const item = items.find((li) => li.productId === preferredProduct) ?? items[0];
    if (!item?.productId) return null;
    const expiryMs = item.expiryTime ? Date.parse(item.expiryTime) : 0;
    return {
      tier: this.productTier.get(item.productId)!,
      productId: item.productId,
      state: sub.subscriptionState ?? 'SUBSCRIPTION_STATE_UNSPECIFIED',
      expiryMs: Number.isFinite(expiryMs) ? expiryMs : 0,
      autoRenewing: !!item.autoRenewingPlan?.autoRenewEnabled,
    };
  }

  private upsert(
    deviceId: string,
    e: { tier: Tier; productId: string; tokenHash: string; state: string; expiryMs: number; autoRenewing: boolean; acknowledged: boolean },
  ) {
    this.db
      .prepare(
        `INSERT INTO entitlements (device_id, tier, product_id, token_hash, state, expiry_ms, auto_renewing, acknowledged, updated_at)
         VALUES (@d, @tier, @p, @th, @s, @x, @ar, @ack, @u)
         ON CONFLICT(device_id) DO UPDATE SET tier=@tier, product_id=@p, token_hash=@th, state=@s, expiry_ms=@x,
           auto_renewing=@ar, acknowledged=@ack, updated_at=@u`,
      )
      .run({
        d: deviceId,
        tier: e.tier,
        p: e.productId,
        th: e.tokenHash,
        s: e.state,
        x: e.expiryMs,
        ar: e.autoRenewing ? 1 : 0,
        ack: e.acknowledged ? 1 : 0,
        u: this.now(),
      });
  }
}
