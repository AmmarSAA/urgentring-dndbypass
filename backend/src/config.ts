import { z } from 'zod';

const bool = (def: boolean) =>
  z
    .enum(['true', 'false', '1', '0', 'yes', 'no', ''])
    .optional()
    .transform((v) => (v === undefined || v === '' ? def : v === 'true' || v === '1' || v === 'yes'));

const int = (def: number, min = 0) =>
  z
    .string()
    .optional()
    .transform((v) => (v === undefined || v === '' ? def : Number(v)))
    .pipe(z.number().int().min(min));

const optStr = z
  .string()
  .optional()
  .transform((v) => (v === undefined || v.trim() === '' ? undefined : v.trim()));

const schema = z.object({
  NODE_ENV: z.string().default('production'),
  HOST: z.string().default('0.0.0.0'),
  PORT: int(8080, 1),
  ADMIN_HOST: z.string().default('127.0.0.1'),
  ADMIN_PORT: int(8081, 1),
  ADMIN_TOKEN: optStr,
  TRUST_PROXY: bool(false),
  PUBLIC_BASE_URL: optStr,
  DATA_DIR: z.string().default('./data'),
  LOG_LEVEL: z.string().default('info'),
  BAILEYS_LOG_LEVEL: z.string().default('silent'),

  ENCRYPTION_KEY: z.string().min(1, 'ENCRYPTION_KEY is required (openssl rand -base64 32)'),

  // Google Play
  PLAY_PACKAGE_NAME: z.string().default('com.dndbypass.urgentring'),
  PLAY_PRODUCT_BASIC: z.string().default('urgentring_basic_monthly'),
  PLAY_PRODUCT_PRO: z.string().default('urgentring_pro_monthly'),
  PLAY_SERVICE_ACCOUNT_JSON: optStr,
  PLAY_SERVICE_ACCOUNT_FILE: optStr,
  PLAY_ALLOW_TEST_PURCHASES: bool(false),
  RTDN_AUDIENCE: optStr,
  RTDN_SERVICE_ACCOUNT_EMAIL: optStr,
  RTDN_SHARED_SECRET: optStr,
  /**
   * Launch promo: while active, every registered device's effective tier is at least this tier
   * (no entitlement rows are written; a higher real subscription still wins). `none` = off.
   */
  FREE_PROMO_TIER: z.enum(['none', 'basic', 'pro']).default('none'),
  /**
   * Optional end of the promo, ISO-8601. A date alone (2027-01-31) means through the end of that
   * day UTC. Empty = no end date.
   */
  FREE_PROMO_UNTIL: optStr,

  // Telegram
  TELEGRAM_MODE: z.enum(['polling', 'webhook', 'off']).default('off'),
  TELEGRAM_BOT_TOKEN: optStr,
  TELEGRAM_BOT_USERNAME: optStr,
  TELEGRAM_WEBHOOK_SECRET: optStr,

  // WhatsApp Cloud API (Pro)
  WA_CLOUD_ENABLED: bool(false),
  WA_CLOUD_TOKEN: optStr,
  WA_CLOUD_PHONE_NUMBER_ID: optStr,
  WA_CLOUD_TEMPLATE_NAME: z.string().default('missed_call_location'),
  WA_CLOUD_TEMPLATE_LANG: z.string().default('en'),
  WA_CLOUD_GRAPH_VERSION: z.string().default('v23.0'),
  WA_CLOUD_APP_SECRET: optStr,
  WA_CLOUD_VERIFY_TOKEN: optStr,

  // Baileys (pool + user sessions)
  WA_POOL_ENABLED: bool(true),
  WA_USER_LINK_ENABLED: bool(true),
  // Remote kill switches for the Baileys-backed features, reported to the app in GET /v1/me
  // `features`. Turning one off hides it in the app and stops routing to it, without an app update.
  FEATURE_WA_POOL: bool(true),
  FEATURE_WA_OWN_LINK: bool(true),
  POOL_LIMIT_PER_MINUTE: int(4, 1),
  POOL_LIMIT_PER_HOUR: int(60, 1),
  POOL_LIMIT_PER_DAY: int(300, 1),
  POOL_MIN_GAP_MS: int(4000),
  POOL_JITTER_MS: int(3000),
  POOL_QUEUE_MAX: int(500, 1),
  POOL_QUEUE_MAX_WAIT_MS: int(600_000, 1000),
  WA_RECONNECT_BASE_MS: int(2000, 100),
  WA_RECONNECT_MAX_MS: int(300_000, 1000),
  WA_PAIRING_TIMEOUT_MS: int(180_000, 10_000),
  WA_TEXT_RETRY_MS: int(1000),
  USER_WA_MAX_SESSIONS: int(50, 0),

  // Abuse limits
  DEVICE_LIMIT_PER_HOUR: int(20, 1),
  DEVICE_LIMIT_PER_DAY: int(100, 1),
  RECIPIENT_LIMIT_PER_HOUR: int(3, 1),
  DEVICE_MAX_RECIPIENTS_PER_DAY: int(10, 1),
  DEVICE_NOT_ON_WA_PER_DAY: int(5, 1),
  NEGATIVE_LOOKUP_TTL_MS: int(86_400_000),
  ENTITLEMENT_MOVES_PER_DAY: int(1, 0),
  ENTITLEMENT_MOVES_PER_30_DAYS: int(4, 0),
  RESTORE_PREV_DEVICE_IDLE_MS: int(900_000),
  BILLING_VERIFY_PER_DEVICE_PER_HOUR: int(10, 1),
  BILLING_VERIFY_PER_IP_PER_HOUR: int(30, 1),
  WEBHOOK_REQUESTS_PER_IP_PER_MINUTE: int(120, 1),
  SENDER_NAME_CHANGES_PER_DAY: int(3, 1),
  DEVICE_REGISTRATIONS_PER_IP_PER_HOUR: int(10, 1),
  REQUESTS_PER_DEVICE_PER_MINUTE: int(120, 1),
  SEND_SYNC_WAIT_MS: int(20_000, 0),
  SEND_LOG_RETENTION_DAYS: int(30, 1),

  // Family v2 (FAMILY_V2.md): verified numbers, in-app end-to-end-encrypted relay, add-requests.
  FEATURE_FAMILY_V2: bool(true),
  /** Optional 32-byte base64 key for number hashes; replaces HKDF(ENCRYPTION_KEY, "family-directory-v1"). */
  FAMILY_PEPPER: optStr,
  FAMILY_NTFY_SERVER: z.string().default('https://ntfy.sh'),
  FAMILY_NTFY_TOKEN: optStr,
  /**
   * Optional origin the backend POSTs to instead of FAMILY_NTFY_SERVER for inboxes on that server,
   * e.g. http://ntfy:80 inside docker compose. Apps still get FAMILY_NTFY_SERVER.
   */
  FAMILY_NTFY_PUBLISH_URL: optStr,
  FAMILY_NTFY_TIMEOUT_MS: int(10_000, 100),
  FAMILY_NTFY_RETRY_MS: int(1000),
  FAMILY_LOOKUP_PER_HOUR: int(20, 1),
  FAMILY_LOOKUP_DISTINCT_PER_DAY: int(30, 1),
  FAMILY_LOOKUP_PER_IP_PER_HOUR: int(60, 1),
  /** Free sender-bound checks ("is this number the sender of a message I got?") per device per hour. */
  FAMILY_SENDER_CHECKS_PER_HOUR: int(120, 1),
  FAMILY_RELAY_PER_HOUR: int(30, 1),
  FAMILY_RELAY_PER_PAIR_PER_HOUR: int(6, 1),
  FAMILY_INBOUND_PER_HOUR: int(60, 1),
  FAMILY_REQUESTS_PER_DAY: int(10, 1),
  FAMILY_REQUEST_MAX_UNANSWERED: int(5, 1),
  FAMILY_MAX_PENDING_IN: int(20, 1),
  FAMILY_REQUEST_TTL_DAYS: int(7, 1),
  FAMILY_REQUEST_DECLINE_COOLDOWN_DAYS: int(30, 0),
  FAMILY_ROTATIONS_PER_DAY: int(3, 1),
  FAMILY_MAX_BLOCKS: int(1000, 1),
  FAMILY_IDLE_DAYS: int(365, 1),
  // One-time codes for number verification
  OTP_SENDERS: z.string().default('cloud,pool'),
  OTP_DEV_LOG: bool(false),
  OTP_TTL_MS: int(600_000, 10_000),
  OTP_MAX_ATTEMPTS: int(5, 1),
  OTP_RESEND_AFTER_MS: int(60_000),
  OTP_PER_NUMBER_PER_HOUR: int(3, 1),
  OTP_PER_NUMBER_PER_DAY: int(6, 1),
  OTP_PER_DEVICE_PER_DAY: int(5, 1),
  OTP_PER_IP_PER_HOUR: int(10, 1),
  OTP_GLOBAL_PER_DAY: int(2000, 1),
  OTP_POOL_PER_DAY: int(100, 0),
  OTP_CONFIRM_PER_DEVICE_PER_HOUR: int(20, 1),
  WA_CLOUD_OTP_TEMPLATE_NAME: z.string().default('urgentring_verify'),
  /** Languages the OTP template is approved in; the first is the fallback. */
  WA_CLOUD_OTP_TEMPLATE_LANGS: z.string().default('en'),
});

export const OTP_SENDER_NAMES = ['cloud', 'pool'] as const;

export type Config = z.infer<typeof schema>;

export function loadConfig(env: Record<string, string | undefined> = process.env): Config {
  const parsed = schema.safeParse(env);
  if (!parsed.success) {
    const msg = parsed.error.issues.map((i) => `${i.path.join('.')}: ${i.message}`).join('; ');
    throw new Error(`Invalid configuration: ${msg}`);
  }
  const c = parsed.data;
  if (c.TELEGRAM_MODE !== 'off' && (!c.TELEGRAM_BOT_TOKEN || !c.TELEGRAM_BOT_USERNAME)) {
    throw new Error('Invalid configuration: TELEGRAM_BOT_TOKEN and TELEGRAM_BOT_USERNAME are required unless TELEGRAM_MODE=off');
  }
  if (c.TELEGRAM_MODE === 'webhook' && (!c.TELEGRAM_WEBHOOK_SECRET || !c.PUBLIC_BASE_URL)) {
    throw new Error('Invalid configuration: TELEGRAM_WEBHOOK_SECRET and PUBLIC_BASE_URL are required for TELEGRAM_MODE=webhook');
  }
  if (c.WA_CLOUD_ENABLED && (!c.WA_CLOUD_TOKEN || !c.WA_CLOUD_PHONE_NUMBER_ID)) {
    throw new Error('Invalid configuration: WA_CLOUD_TOKEN and WA_CLOUD_PHONE_NUMBER_ID are required when WA_CLOUD_ENABLED=true');
  }
  if (c.RTDN_AUDIENCE && !c.RTDN_SERVICE_ACCOUNT_EMAIL) {
    throw new Error('Invalid configuration: RTDN_SERVICE_ACCOUNT_EMAIL is required when RTDN_AUDIENCE is set');
  }
  if (c.OTP_DEV_LOG && c.NODE_ENV === 'production') {
    throw new Error('Invalid configuration: OTP_DEV_LOG=true is not allowed with NODE_ENV=production (codes would be logged)');
  }
  for (const s of c.OTP_SENDERS.split(',').map((x) => x.trim()).filter(Boolean)) {
    if (!(OTP_SENDER_NAMES as readonly string[]).includes(s)) {
      throw new Error(`Invalid configuration: OTP_SENDERS: unknown sender "${s}" (allowed: ${OTP_SENDER_NAMES.join(', ')})`);
    }
  }
  if (c.FAMILY_PEPPER && Buffer.from(c.FAMILY_PEPPER, 'base64').length !== 32) {
    throw new Error('Invalid configuration: FAMILY_PEPPER must be 32 bytes, base64 (openssl rand -base64 32)');
  }
  if (!/^https?:\/\/[^/\s]+$/.test(c.FAMILY_NTFY_SERVER.replace(/\/+$/, ''))) {
    throw new Error('Invalid configuration: FAMILY_NTFY_SERVER must be an http(s) origin, e.g. https://ntfy.example.com');
  }
  c.FAMILY_NTFY_SERVER = c.FAMILY_NTFY_SERVER.replace(/\/+$/, '');
  if (c.FAMILY_NTFY_PUBLISH_URL !== undefined) {
    if (!/^https?:\/\/[^/\s]+$/.test(c.FAMILY_NTFY_PUBLISH_URL.replace(/\/+$/, ''))) {
      throw new Error('Invalid configuration: FAMILY_NTFY_PUBLISH_URL must be an http(s) origin, e.g. http://ntfy:80');
    }
    c.FAMILY_NTFY_PUBLISH_URL = c.FAMILY_NTFY_PUBLISH_URL.replace(/\/+$/, '');
  }
  if (c.NODE_ENV === 'production' && !['127.0.0.1', '::1', 'localhost'].includes(c.ADMIN_HOST)) {
    throw new Error('Invalid configuration: ADMIN_HOST must be a loopback address (127.0.0.1) with NODE_ENV=production');
  }
  if (c.FREE_PROMO_UNTIL !== undefined && parsePromoUntil(c.FREE_PROMO_UNTIL) === null) {
    throw new Error('Invalid configuration: FREE_PROMO_UNTIL must be an ISO-8601 date or date-time, e.g. 2027-01-31 or 2027-01-31T23:59:59Z');
  }
  return c;
}

/**
 * FREE_PROMO_UNTIL as epoch ms (exclusive end), or null when unparseable. A bare date
 * (YYYY-MM-DD) covers that whole day UTC, so the promo ends at the following midnight UTC.
 */
export function parsePromoUntil(v: string): number | null {
  const s = v.trim();
  if (/^\d{4}-\d{2}-\d{2}$/.test(s)) {
    const start = Date.parse(`${s}T00:00:00Z`);
    return Number.isFinite(start) ? start + 86_400_000 : null;
  }
  if (!/^\d{4}-\d{2}-\d{2}T/.test(s)) return null;
  const ms = Date.parse(s);
  return Number.isFinite(ms) ? ms : null;
}

/** Config for tests: sensible defaults plus overrides. */
export function testConfig(overrides: Record<string, string> = {}): Config {
  return loadConfig({
    ENCRYPTION_KEY: Buffer.alloc(32, 7).toString('base64'),
    NODE_ENV: 'test',
    LOG_LEVEL: 'silent',
    POOL_MIN_GAP_MS: '0',
    POOL_JITTER_MS: '0',
    SEND_SYNC_WAIT_MS: '2000',
    WA_TEXT_RETRY_MS: '5',
    ...overrides,
  });
}
