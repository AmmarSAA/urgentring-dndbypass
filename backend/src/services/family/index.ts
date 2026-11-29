import { randomBytes } from 'node:crypto';
import type { Logger } from 'pino';
import type { Config } from '../../config.js';
import { FamilyKeys } from '../../crypto.js';
import type { DB } from '../../db.js';
import type { CloudApiClient } from '../../whatsapp/cloudApi.js';
import type { PoolManager } from '../../whatsapp/pool.js';
import type { OptOutService } from '../optout.js';
import { DirectoryService } from './directory.js';
import { IdentityService } from './identity.js';
import { defaultOtpSenders, type OtpSender } from './otp.js';
import { RelayService, sysWrapper, type NtfyPublisher } from './relay.js';
import { RequestService } from './requests.js';
import { DAY, MOVED_TTL_MS, purgeFamilyRows, RETIRED_KEY_TTL_MS, FamilyStore } from './store.js';

export interface FamilyDeps {
  cfg: Config;
  db: DB;
  log: Logger;
  optout: OptOutService;
  cloud: CloudApiClient;
  pool: PoolManager | null;
  ntfy: NtfyPublisher;
  /** Tests inject a capturing sender; production builds them from OTP_SENDERS. */
  otpSenders?: OtpSender[];
  now: () => number;
}

export class FamilyService {
  readonly store: FamilyStore;
  readonly relay: RelayService;
  readonly identity: IdentityService;
  readonly directory: DirectoryService;
  readonly requests: RequestService;

  constructor(private readonly deps: FamilyDeps) {
    const { cfg, db, log, now } = deps;
    this.store = new FamilyStore(db, new FamilyKeys(cfg.ENCRYPTION_KEY, cfg.FAMILY_PEPPER), now);
    this.relay = new RelayService(cfg, this.store, deps.ntfy, log);
    const senders = deps.otpSenders ?? defaultOtpSenders(cfg, deps.cloud, deps.pool, this.store, log);
    this.identity = new IdentityService(cfg, this.store, deps.optout, senders, this.relay, log);
    this.directory = new DirectoryService(cfg, this.store);
    this.requests = new RequestService(cfg, this.store, this.relay);
  }

  get enabled(): boolean {
    return this.deps.cfg.FEATURE_FAMILY_V2;
  }

  /** 15-minute maintenance (FAMILY_V2.md section 10). */
  prune(): void {
    const t = this.deps.now();
    const db = this.deps.db;
    this.requests.prune();
    db.prepare('DELETE FROM family_otps WHERE expires_at < ?').run(t - DAY);
    db.prepare('DELETE FROM family_otp_events WHERE ts < ?').run(t - DAY);
    db.prepare('DELETE FROM family_pair_cooldowns WHERE until < ?').run(t);
    db.prepare('DELETE FROM family_lookup_log WHERE ts < ?').run(t - 2 * DAY);
    db.prepare('DELETE FROM family_relay_log WHERE ts < ?').run(t - 7 * DAY);
    db.prepare('DELETE FROM family_idempotency WHERE ts < ?').run(t - DAY);
    db.prepare('DELETE FROM family_moved WHERE ts < ?').run(t - MOVED_TTL_MS);
    db.prepare('DELETE FROM family_retired_keys WHERE retired_at < ?').run(t - RETIRED_KEY_TTL_MS);
    // Identities of installs whose token has been idle for FAMILY_IDLE_DAYS.
    const idle = db
      .prepare('SELECT f.device_id AS id FROM family_identities f JOIN devices d ON d.id = f.device_id WHERE d.last_seen_at < ?')
      .all(t - this.deps.cfg.FAMILY_IDLE_DAYS * DAY) as { id: string }[];
    for (const r of idle) db.transaction(() => purgeFamilyRows(db, r.id, t))();
  }

  /** With FAMILY_NTFY_TOKEN set, checks once at startup that the backend can publish. Never throws. */
  async checkNtfy(): Promise<boolean> {
    if (!this.deps.cfg.FAMILY_NTFY_TOKEN) return true;
    const ok = await this.deps.ntfy
      .publish(this.deps.cfg.FAMILY_NTFY_SERVER, `fam_ping_${randomBytes(9).toString('base64url')}`, sysWrapper('requests_changed'))
      .catch(() => false);
    if (!ok) this.deps.log.error('family: cannot publish to FAMILY_NTFY_SERVER with FAMILY_NTFY_TOKEN; in-app delivery will fail');
    return ok;
  }
}

export { purgeFamilyRows };
export type { NtfyPublisher, OtpSender };
