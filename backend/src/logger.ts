import pino, { type Logger, type LoggerOptions } from 'pino';

/**
 * Fields that must never reach logs: coordinates, phone numbers, tokens, codes, message text.
 * Paths cover top-level objects plus one level of nesting (pino redact does not support deep wildcards).
 */
const SENSITIVE = [
  'lat', 'lng', 'latitude', 'longitude', 'accuracyM', 'to', 'phone', 'phoneNumber', 'jid', 'text',
  'token', 'purchaseToken', 'code', 'pairingCode', 'senderName', 'chatId', 'secret', 'authorization',
  // Family v2
  'numbers', 'number', 'envelope', 'env', 'publicKey', 'spk', 'topic', 'inbox',
];
// Not redacted on purpose: `devOtp`, logged only by DevLogOtpSender, which config refuses to run
// with NODE_ENV=production (FAMILY_V2.md section 4.2). Nothing else may use that field name.

export const redactPaths = [
  'req.headers.authorization',
  'req.headers["x-hub-signature-256"]',
  'req.headers["x-telegram-bot-api-secret-token"]',
  'headers.authorization',
  ...SENSITIVE,
  ...SENSITIVE.map((k) => `*.${k}`),
  ...SENSITIVE.map((k) => `body.${k}`),
];

export const loggerOptions = (level: string): LoggerOptions => ({
  level,
  redact: { paths: redactPaths, censor: '[redacted]' },
  serializers: {
    // Only method + route pattern: no query strings (webhook tokens), no IPs, no headers.
    req: (req: { method?: string; routeOptions?: { url?: string }; url?: string }) => ({
      method: req.method,
      route: req.routeOptions?.url ?? (req.url ? req.url.split('?')[0] : undefined),
    }),
    res: (res: { statusCode?: number }) => ({ statusCode: res.statusCode }),
  },
});

export function createLogger(level: string): Logger {
  return pino(loggerOptions(level));
}
