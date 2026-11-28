import { randomUUID } from 'node:crypto';
import type { Logger } from 'pino';
import type { Config } from '../config.js';
import type { DB } from '../db.js';
import { ApiError, hasTier, type Tier } from '../errors.js';
import type { CloudApiClient } from '../whatsapp/cloudApi.js';
import type { PoolManager, PoolOutcome } from '../whatsapp/pool.js';
import type { UserLinkManager } from '../whatsapp/userLinks.js';
import type { TelegramService } from '../telegram/service.js';
import type { DeviceRow } from './devices.js';
import type { Channel, LimitService } from './limits.js';
import { buildTelegramText, buildWhatsAppText, cloudTemplateParams, normalizeSenderName, senderNameProblem, type LocationFix } from './message.js';
import type { OptOutService } from './optout.js';

export interface SendRequest {
  channels: Channel[];
  to?: string | undefined;
  senderName: string;
  lat: number;
  lng: number;
  accuracyM?: number | undefined;
  fixTimeMs: number;
  timeZone?: string | undefined;
  idempotencyKey?: string | undefined;
}

export type WaRoute = 'own' | 'cloud_api' | 'pool';

export interface Features {
  waPool: boolean;
  waOwnLink: boolean;
  waCloud: boolean;
  telegram: boolean;
  /** Family v2: number verification, in-app encrypted relay, add-requests (FEATURE_FAMILY_V2). */
  familyV2: boolean;
}

export interface ChannelResult {
  channel: Channel;
  status: 'sent' | 'queued' | 'skipped' | 'failed';
  route?: WaRoute;
  error?: string;
  requiredTier?: Tier;
  sendId?: string;
  chats?: number;
  /** WhatsApp only: the location was delivered but the explanatory text was not. */
  partial?: true;
}

const CHANNEL_TIER: Record<Channel, Tier> = { whatsapp: 'basic', telegram: 'basic' };
const FINAL_ERRORS = new Set(['not_on_whatsapp', 'cancelled']);

export class SendService {
  private readonly pending = new Map<string, { deviceId: string; result: ChannelResult; ts: number }>();
  /** deviceId + NUL + idempotencyKey -> the in-progress send, so concurrent retries never double-send. */
  private readonly inflight = new Map<string, Promise<{ results: ChannelResult[] }>>();
  /** Devices wiped while work was still running: late results are dropped. */
  private readonly wiped = new Set<string>();

  constructor(
    private readonly db: DB,
    private readonly cfg: Config,
    private readonly limits: LimitService,
    private readonly optout: OptOutService,
    private readonly pool: PoolManager | null,
    private readonly userLinks: UserLinkManager | null,
    private readonly cloud: CloudApiClient | null,
    private readonly telegram: TelegramService,
    private readonly log: Logger,
    private readonly now: () => number = Date.now,
  ) {}

  /** Server-wide feature switches (GET /v1/me `features`). Off means hidden in the app and never routed to. */
  features(): Features {
    return {
      waPool: this.cfg.FEATURE_WA_POOL && this.pool !== null,
      waOwnLink: this.cfg.FEATURE_WA_OWN_LINK && this.userLinks !== null,
      waCloud: this.cloud?.enabled === true,
      telegram: this.telegram.enabled,
      familyV2: this.cfg.FEATURE_FAMILY_V2,
    };
  }

  /** WhatsApp routes available right now for a tier/device (used by GET /v1/me as well). */
  whatsappRoutes(deviceId: string, tier: Tier): WaRoute[] {
    const routes: WaRoute[] = [];
    if (!hasTier(tier, 'basic')) return routes;
    if (tier === 'pro') {
      if (this.cfg.FEATURE_WA_OWN_LINK && this.userLinks?.openSession(deviceId)) routes.push('own');
      if (this.cloud?.enabled) routes.push('cloud_api');
    }
    if (this.cfg.FEATURE_WA_POOL && this.pool?.hasCapacity) routes.push('pool');
    return routes;
  }

  async send(device: DeviceRow, tier: Tier, req: SendRequest, subject: string = `dev:${device.id}`): Promise<{ results: ChannelResult[] }> {
    const key = req.idempotencyKey;
    if (!key) return this.doSend(device, tier, req, subject);
    const hit = this.db.prepare('SELECT response FROM idempotency WHERE device_id = ? AND key = ?').get(device.id, key) as
      | { response: string }
      | undefined;
    if (hit) return this.refreshQueued(JSON.parse(hit.response));
    // Reserve the key synchronously (before any await) so a parallel retry joins this request.
    const k = `${device.id}\0${key}`;
    const running = this.inflight.get(k);
    if (running) return running.then((r) => this.refreshQueued(r));
    const p = this.doSend(device, tier, req, subject).then((response) => {
      if (!this.wiped.has(device.id)) {
        this.db
          .prepare('INSERT OR REPLACE INTO idempotency (device_id, key, response, ts) VALUES (?,?,?,?)')
          .run(device.id, key, JSON.stringify(response), this.now());
      }
      return response;
    });
    this.inflight.set(k, p);
    try {
      return await p;
    } finally {
      this.inflight.delete(k);
    }
  }

  /** DELETE /v1/devices/me: cancel queued pool jobs and forget pending results for the device. */
  forgetDevice(deviceId: string): void {
    this.wiped.add(deviceId);
    this.pool?.cancelFor(deviceId);
    for (const [k, v] of this.pending) if (v.deviceId === deviceId) this.pending.delete(k);
  }

  private async doSend(device: DeviceRow, tier: Tier, req: SendRequest, subject: string): Promise<{ results: ChannelResult[] }> {
    const senderName = normalizeSenderName(req.senderName);
    const problem = senderNameProblem(senderName);
    if (problem) throw new ApiError(400, 'invalid_request', `senderName: ${problem}`);
    if (req.channels.includes('whatsapp') && !req.to) throw new ApiError(400, 'invalid_request', 'to is required for whatsapp');

    const allowed = req.channels.filter((c) => hasTier(tier, CHANNEL_TIER[c]));
    if (!allowed.length) {
      throw new ApiError(403, 'tier_required', 'Server sending requires a Basic or Pro membership', { requiredTier: 'basic' });
    }
    this.limits.checkSenderName(subject, senderName);

    const fix: LocationFix = { lat: req.lat, lng: req.lng, accuracyM: req.accuracyM, fixTimeMs: req.fixTimeMs, timeZone: req.timeZone };
    const tasks = req.channels.map(async (channel): Promise<ChannelResult> => {
      if (!allowed.includes(channel)) return { channel, status: 'skipped', error: 'tier_required', requiredTier: CHANNEL_TIER[channel] };
      if (channel === 'telegram') return this.sendTelegram(device.id, subject, senderName, fix);
      return this.sendWhatsApp(device.id, subject, tier, req.to!, senderName, fix);
    });
    return { results: await Promise.all(tasks) };
  }

  getPending(deviceId: string, sendId: string): ChannelResult | null {
    const p = this.pending.get(sendId);
    if (!p || p.deviceId !== deviceId) return null;
    return p.result;
  }

  prune(): void {
    const t = this.now();
    for (const [k, v] of this.pending) if (t - v.ts > 3_600_000) this.pending.delete(k);
    this.wiped.clear();
    this.limits.prune();
    this.db.prepare('DELETE FROM idempotency WHERE ts < ?').run(t - 86_400_000);
    this.db.prepare('DELETE FROM send_log WHERE ts < ?').run(t - this.cfg.SEND_LOG_RETENTION_DAYS * 86_400_000);
    // Sender-name locks kept for a wiped install's subscription expire with its last send_log row.
    this.db
      .prepare(
        `DELETE FROM subject_names WHERE subject LIKE 'ent:%'
           AND NOT EXISTS (SELECT 1 FROM entitlements e WHERE 'ent:' || e.token_hash = subject_names.subject)
           AND NOT EXISTS (SELECT 1 FROM send_log l WHERE l.subject = subject_names.subject)`,
      )
      .run();
  }

  private refreshQueued(resp: { results: ChannelResult[] }) {
    return {
      results: resp.results.map((r) => {
        if (r.status !== 'queued' || !r.sendId) return r;
        const p = this.pending.get(r.sendId);
        return p ? { ...p.result } : r;
      }),
    };
  }

  private async sendTelegram(deviceId: string, subject: string, senderName: string, fix: LocationFix): Promise<ChannelResult> {
    if (!this.telegram.enabled) return { channel: 'telegram', status: 'skipped', error: 'no_route' };
    if (!this.telegram.links(deviceId).length) return { channel: 'telegram', status: 'skipped', error: 'telegram_not_linked' };
    if (this.limits.check(subject, 'telegram', null)) return { channel: 'telegram', status: 'skipped', error: 'rate_limited' };
    const row = this.limits.record(deviceId, subject, 'telegram', 'bot', null, 'queued');
    const r = await this.telegram.send(deviceId, fix.lat, fix.lng, fix.accuracyM, buildTelegramText(senderName, fix));
    this.limits.update(row, 'bot', r.status === 'sent' ? 'sent' : 'failed');
    return r.status === 'sent'
      ? { channel: 'telegram', status: 'sent', chats: r.chats }
      : { channel: 'telegram', status: r.status, error: r.error };
  }

  private async sendWhatsApp(deviceId: string, subject: string, tier: Tier, to: string, senderName: string, fix: LocationFix): Promise<ChannelResult> {
    if (this.optout.isBlocked(to, deviceId)) return { channel: 'whatsapp', status: 'skipped', error: 'recipient_opted_out' };
    const rh = this.optout.recipientHash(to);
    if (this.limits.check(subject, 'whatsapp', rh)) return { channel: 'whatsapp', status: 'skipped', error: 'rate_limited' };
    if (this.limits.knownNotOnWhatsApp(rh)) {
      // Cached miss: answer without another contact-discovery lookup on a WhatsApp number.
      this.limits.record(deviceId, subject, 'whatsapp', null, rh, 'not_on_whatsapp');
      return { channel: 'whatsapp', status: 'failed', error: 'not_on_whatsapp' };
    }

    const routes = this.whatsappRoutes(deviceId, tier);
    // Pool may be recovering (numbers reconnecting); still allow queueing if any pool number exists.
    if (this.cfg.FEATURE_WA_POOL && !routes.includes('pool') && this.pool?.hasCapacity) routes.push('pool');
    if (!routes.length) return { channel: 'whatsapp', status: 'failed', error: 'no_route' };

    const row = this.limits.record(deviceId, subject, 'whatsapp', null, rh, 'queued');
    const text = buildWhatsAppText(senderName, fix);
    const loc = { lat: round5(fix.lat), lng: round5(fix.lng), accuracyM: fix.accuracyM, name: `${senderName}'s location` };
    let lastError = 'no_route';

    for (const route of routes) {
      if (route === 'own') {
        const s = this.userLinks?.openSession(deviceId);
        if (!s) continue;
        const o = await s.send(to, loc, text);
        if (o.ok) return this.done(row, route, o.partial);
        lastError = o.error;
      } else if (route === 'cloud_api') {
        const o = await this.cloud!.sendTemplate(to, cloudTemplateParams(senderName, fix));
        if (o.ok) return this.done(row, route);
        lastError = o.error;
      } else {
        const job = this.pool!.enqueue(to, loc, text, deviceId);
        const raced = await raceTimeout(job, this.cfg.SEND_SYNC_WAIT_MS);
        if (raced === TIMEOUT) {
          const sendId = randomUUID();
          const queued: ChannelResult = { channel: 'whatsapp', status: 'queued', route: 'pool', sendId };
          this.pending.set(sendId, { deviceId, result: queued, ts: this.now() });
          void job.then((o) => {
            if (this.wiped.has(deviceId)) return; // device deleted meanwhile
            const final = this.finalFromPool(row, rh, o, sendId);
            this.pending.set(sendId, { deviceId, result: final, ts: this.now() });
          });
          return queued;
        }
        const o = raced as PoolOutcome;
        if (o.ok) return this.done(row, 'pool', o.partial);
        lastError = o.error;
      }
      if (FINAL_ERRORS.has(lastError)) break;
    }
    if (lastError === 'not_on_whatsapp') this.limits.rememberNotOnWhatsApp(rh);
    this.limits.update(row, null, lastError === 'not_on_whatsapp' ? 'not_on_whatsapp' : 'failed');
    return { channel: 'whatsapp', status: 'failed', error: lastError === 'shutting_down' ? 'transient' : lastError };
  }

  private finalFromPool(row: number, rh: string, o: PoolOutcome, sendId: string): ChannelResult {
    if (o.ok) {
      this.limits.update(row, 'pool', 'sent');
      return { channel: 'whatsapp', status: 'sent', route: 'pool', sendId, ...(o.partial ? { partial: true as const } : {}) };
    }
    if (o.error === 'not_on_whatsapp') this.limits.rememberNotOnWhatsApp(rh);
    this.limits.update(row, 'pool', o.error === 'not_on_whatsapp' ? 'not_on_whatsapp' : 'failed');
    return { channel: 'whatsapp', status: 'failed', route: 'pool', error: o.error === 'shutting_down' ? 'transient' : o.error, sendId };
  }

  private done(row: number, route: WaRoute, partial?: boolean): ChannelResult {
    this.limits.update(row, route, 'sent');
    return { channel: 'whatsapp', status: 'sent', route, ...(partial ? { partial: true as const } : {}) };
  }
}

const TIMEOUT = Symbol('timeout');

function raceTimeout<T>(p: Promise<T>, ms: number): Promise<T | typeof TIMEOUT> {
  return new Promise((resolve) => {
    const t = setTimeout(() => resolve(TIMEOUT), ms);
    p.then(
      (v) => {
        clearTimeout(t);
        resolve(v);
      },
      () => {
        clearTimeout(t);
        resolve({ ok: false, error: 'transient' } as T);
      },
    );
  });
}

function round5(n: number): number {
  return Math.round(n * 1e5) / 1e5;
}
