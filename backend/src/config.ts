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
});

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
  return c;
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
