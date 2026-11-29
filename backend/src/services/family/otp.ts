import type { Logger } from 'pino';
import type { Config } from '../../config.js';
import type { CloudApiClient } from '../../whatsapp/cloudApi.js';
import type { PoolManager } from '../../whatsapp/pool.js';
import { DAY, type FamilyStore } from './store.js';

export type OtpSenderName = 'whatsapp_cloud' | 'whatsapp_pool' | 'sms' | 'dev_log';
export type OtpSendOutcome = { ok: true } | { ok: false; error: 'not_on_whatsapp' | 'transient' | 'failed' };

/** Delivers a verification code. Tried in order; only `transient` moves on to the next sender. */
export interface OtpSendContext {
  verificationId: string;
}

export interface OtpSender {
  readonly name: OtpSenderName;
  available(): boolean;
  send(toE164: string, code: string, locale: string, ctx?: OtpSendContext): Promise<OtpSendOutcome>;
}

/**
 * Later provider hook (Twilio Verify, MessageBird, ...). Not implemented or registered yet:
 * `channel: "sms"` returns 400 until a class implementing this exists.
 */
export interface SmsOtpSender extends OtpSender {
  readonly name: 'sms';
}

export function poolOtpText(code: string): string {
  return `Urgent Ring code: ${code}. It expires in 10 minutes. Don't share it with anyone. If you didn't ask for this code, ignore this message.`;
}

/** The owner's official WhatsApp Business number, AUTHENTICATION template with a copy-code button. */
export class CloudOtpSender implements OtpSender {
  readonly name = 'whatsapp_cloud' as const;
  constructor(private readonly cfg: Config, private readonly cloud: CloudApiClient) {}

  available(): boolean {
    return this.cloud.enabled;
  }

  /** Picks the template language: the locale's primary subtag if the template is approved in it. */
  language(locale: string): string {
    const langs = this.cfg.WA_CLOUD_OTP_TEMPLATE_LANGS.split(',').map((s) => s.trim()).filter(Boolean);
    const want = locale.replace('-', '_');
    if (langs.includes(want)) return want;
    const primary = want.split('_')[0]!;
    return langs.includes(primary) ? primary : (langs[0] ?? 'en');
  }

  async send(toE164: string, code: string, locale: string): Promise<OtpSendOutcome> {
    return this.cloud.sendAuthTemplate(toE164, code, this.language(locale));
  }
}

/**
 * One of the owner's shared Baileys numbers. Uses the pool's pacing and window counters, plus a
 * pool-wide daily cap (OTP_POOL_PER_DAY): unsolicited one-off messages are the main ban risk.
 */
export class PoolOtpSender implements OtpSender {
  readonly name = 'whatsapp_pool' as const;
  constructor(private readonly cfg: Config, private readonly pool: PoolManager | null, private readonly store: FamilyStore) {}

  available(): boolean {
    if (!this.cfg.FEATURE_WA_POOL || !this.pool || !this.pool.hasCapacity) return false;
    return this.store.countEvents('pool', this.store.now() - DAY) < this.cfg.OTP_POOL_PER_DAY;
  }

  async send(toE164: string, code: string): Promise<OtpSendOutcome> {
    this.store.addEvent('pool');
    const o = await this.pool!.enqueueText(toE164, poolOtpText(code));
    if (o.ok) return { ok: true };
    if (o.error === 'not_on_whatsapp') return { ok: false, error: 'not_on_whatsapp' };
    if (o.error === 'failed') return { ok: false, error: 'failed' };
    return { ok: false, error: 'transient' };
  }
}

/** Development only (OTP_DEV_LOG=true; config refuses it in production). Logs the code, never the number. */
export class DevLogOtpSender implements OtpSender {
  readonly name = 'dev_log' as const;
  constructor(private readonly enabled: boolean, private readonly log: Logger) {}

  available(): boolean {
    return this.enabled;
  }

  async send(_toE164: string, code: string, _locale: string, ctx?: OtpSendContext): Promise<OtpSendOutcome> {
    this.log.warn({ verificationId: ctx?.verificationId, devOtp: code }, 'DEV OTP');
    return { ok: true };
  }
}

export function defaultOtpSenders(cfg: Config, cloud: CloudApiClient, pool: PoolManager | null, store: FamilyStore, log: Logger): OtpSender[] {
  const out: OtpSender[] = [];
  for (const name of cfg.OTP_SENDERS.split(',').map((s) => s.trim()).filter(Boolean)) {
    if (name === 'cloud') out.push(new CloudOtpSender(cfg, cloud));
    if (name === 'pool') out.push(new PoolOtpSender(cfg, pool, store));
  }
  if (cfg.OTP_DEV_LOG) out.push(new DevLogOtpSender(true, log));
  return out;
}
