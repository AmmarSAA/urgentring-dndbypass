import { createHmac, timingSafeEqual } from 'node:crypto';
import type { Logger } from 'pino';
import type { Config } from '../config.js';
import { parseOptKeyword } from '../services/message.js';
import type { WaSendOutcome } from './session.js';

export type FetchLike = (url: string, init: { method: string; headers: Record<string, string>; body: string }) => Promise<{
  ok: boolean;
  status: number;
  json(): Promise<unknown>;
}>;

const NOT_ON_WA = new Set([131026]);
const TRANSIENT = new Set([4, 80007, 130429, 131000, 131016, 131047, 131049, 131056, 133004]);

/** Official WhatsApp Business Cloud API (Graph API /{phone-number-id}/messages, template message). */
export class CloudApiClient {
  constructor(private readonly cfg: Config, private readonly fetchImpl: FetchLike, private readonly log: Logger) {}

  get enabled(): boolean {
    return this.cfg.WA_CLOUD_ENABLED && !!this.cfg.WA_CLOUD_TOKEN && !!this.cfg.WA_CLOUD_PHONE_NUMBER_ID;
  }

  buildPayload(toE164: string, params: [string, string]) {
    return {
      messaging_product: 'whatsapp',
      recipient_type: 'individual',
      to: toE164.replace(/\D/g, ''),
      type: 'template',
      template: {
        name: this.cfg.WA_CLOUD_TEMPLATE_NAME,
        language: { code: this.cfg.WA_CLOUD_TEMPLATE_LANG },
        components: [
          {
            type: 'body',
            parameters: params.map((text) => ({ type: 'text', text })),
          },
        ],
      },
    };
  }

  /** AUTHENTICATION-category template with a copy-code button (family number verification). */
  buildAuthPayload(toE164: string, code: string, lang: string) {
    return {
      messaging_product: 'whatsapp',
      recipient_type: 'individual',
      to: toE164.replace(/\D/g, ''),
      type: 'template',
      template: {
        name: this.cfg.WA_CLOUD_OTP_TEMPLATE_NAME,
        language: { code: lang },
        components: [
          { type: 'body', parameters: [{ type: 'text', text: code }] },
          { type: 'button', sub_type: 'url', index: '0', parameters: [{ type: 'text', text: code }] },
        ],
      },
    };
  }

  sendAuthTemplate(toE164: string, code: string, lang: string): Promise<WaSendOutcome> {
    return this.post(this.buildAuthPayload(toE164, code, lang));
  }

  sendTemplate(toE164: string, params: [string, string]): Promise<WaSendOutcome> {
    return this.post(this.buildPayload(toE164, params));
  }

  private async post(payload: unknown): Promise<WaSendOutcome> {
    const url = `https://graph.facebook.com/${this.cfg.WA_CLOUD_GRAPH_VERSION}/${this.cfg.WA_CLOUD_PHONE_NUMBER_ID}/messages`;
    try {
      const res = await this.fetchImpl(url, {
        method: 'POST',
        headers: { Authorization: `Bearer ${this.cfg.WA_CLOUD_TOKEN}`, 'Content-Type': 'application/json' },
        body: JSON.stringify(payload),
      });
      if (res.ok) return { ok: true };
      const body = (await res.json().catch(() => ({}))) as { error?: { code?: number } };
      const code = body.error?.code;
      this.log.warn({ status: res.status, graphCode: code }, 'cloud api send rejected');
      if (code !== undefined && NOT_ON_WA.has(code)) return { ok: false, error: 'not_on_whatsapp' };
      if (res.status >= 500 || res.status === 429 || (code !== undefined && TRANSIENT.has(code))) return { ok: false, error: 'transient' };
      return { ok: false, error: 'failed' };
    } catch (err) {
      this.log.warn({ err: (err as Error).message }, 'cloud api network error');
      return { ok: false, error: 'transient' };
    }
  }
}

/** Verifies X-Hub-Signature-256 ("sha256=<hex>") over the raw request body. */
export function verifyHubSignature(appSecret: string, rawBody: Buffer, header: string | undefined): boolean {
  if (!header || !header.startsWith('sha256=')) return false;
  const expected = createHmac('sha256', appSecret).update(rawBody).digest();
  const given = Buffer.from(header.slice(7), 'hex');
  return given.length === expected.length && timingSafeEqual(given, expected);
}

/** Extracts STOP/START keywords from a Cloud API webhook payload. */
export function extractKeywords(payload: unknown): { from: string; keyword: 'STOP' | 'START' }[] {
  const out: { from: string; keyword: 'STOP' | 'START' }[] = [];
  const entries = (payload as { entry?: unknown[] })?.entry;
  if (!Array.isArray(entries)) return out;
  for (const entry of entries) {
    const changes = (entry as { changes?: unknown[] })?.changes;
    if (!Array.isArray(changes)) continue;
    for (const ch of changes) {
      const messages = (ch as { value?: { messages?: unknown[] } })?.value?.messages;
      if (!Array.isArray(messages)) continue;
      for (const m of messages as any[]) {
        const text = m?.text?.body ?? m?.button?.text ?? m?.interactive?.button_reply?.title;
        const kw = parseOptKeyword(text);
        const from = typeof m?.from === 'string' ? m.from.replace(/\D/g, '') : '';
        if (kw && /^\d{7,15}$/.test(from)) out.push({ from: `+${from}`, keyword: kw });
      }
    }
  }
  return out;
}
