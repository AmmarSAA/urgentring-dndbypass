import Fastify, { type FastifyInstance, type FastifyReply, type FastifyRequest } from 'fastify';
import rateLimit from '@fastify/rate-limit';
import type { Logger } from 'pino';
import { z } from 'zod';
import type { Config } from './config.js';
import { Crypto, safeEqual } from './crypto.js';
import type { DB } from './db.js';
import { ApiError, E164, hasTier, requireTier } from './errors.js';
import { loggerOptions } from './logger.js';
import type { PlayApi } from './billing/play.js';
import { DeviceService, type DeviceRow } from './services/devices.js';
import { EntitlementService } from './services/entitlements.js';
import { LimitService } from './services/limits.js';
import { isValidTimeZone } from './services/message.js';
import { OptOutService } from './services/optout.js';
import { SendService } from './services/send.js';
import { EncryptedAuthStore } from './whatsapp/authState.js';
import { CloudApiClient, extractKeywords, verifyHubSignature, type FetchLike } from './whatsapp/cloudApi.js';
import { PoolManager } from './whatsapp/pool.js';
import type { SessionDeps, SocketFactory } from './whatsapp/session.js';
import { UserLinkManager } from './whatsapp/userLinks.js';
import { WindowLimiter } from './services/windowLimiter.js';
import { TelegramService, type TelegramSender } from './telegram/service.js';
import { registerFamilyRoutes } from './familyRoutes.js';
import { FamilyService, type NtfyPublisher, type OtpSender } from './services/family/index.js';
import { HttpNtfyPublisher } from './services/family/relay.js';

export interface OidcClaims {
  email?: string;
  email_verified?: boolean;
}

export interface AppDeps {
  cfg: Config;
  db: DB;
  log: Logger;
  play: PlayApi | null;
  socketFactory: SocketFactory | null;
  fetchImpl?: FetchLike;
  /** Injected in tests; in production the grammY bot sets `telegram.sender`. */
  telegramSender?: TelegramSender;
  verifyOidc?: (idToken: string, audience: string) => Promise<OidcClaims | null>;
  now?: () => number;
  /** Family v2 inbox publisher; defaults to HTTP POSTs to FAMILY_NTFY_SERVER. */
  ntfy?: NtfyPublisher;
  /** Family v2 OTP senders; default built from OTP_SENDERS (+ dev log). */
  otpSenders?: OtpSender[];
}

export interface Services {
  crypto: Crypto;
  devices: DeviceService;
  entitlements: EntitlementService;
  limits: LimitService;
  optout: OptOutService;
  telegram: TelegramService;
  pool: PoolManager | null;
  userLinks: UserLinkManager | null;
  cloud: CloudApiClient;
  send: SendService;
  authStore: EncryptedAuthStore;
  family: FamilyService;
}

declare module 'fastify' {
  interface FastifyRequest {
    device?: DeviceRow;
    rawBody?: Buffer;
  }
}

// ---------- request schemas ----------

const registerBody = z.object({ platform: z.string().max(20).optional(), appVersion: z.string().max(40).optional() }).strict();
// Play purchase tokens are long opaque strings of [A-Za-z0-9._-]; anything else is rejected before calling Google.
const verifyBody = z
  .object({
    productId: z.string().min(1).max(100),
    purchaseToken: z.string().min(10).max(4096).regex(/^[A-Za-z0-9._:-]+$/, 'not a Play purchase token'),
    restore: z.boolean().optional(),
  })
  .strict();
const linkWaBody = z.object({ phoneNumber: z.string().regex(E164, 'must be E.164, e.g. +447700900123') }).strict();
const tgDeleteBody = z.object({ chatId: z.string().max(32).optional() }).strict();
const sendBody = z
  .object({
    channels: z.array(z.enum(['whatsapp', 'telegram'])).min(1).max(2).refine((a) => new Set(a).size === a.length, 'channels must be unique'),
    to: z.string().regex(E164, 'must be E.164, e.g. +15551234567').optional(),
    senderName: z.string().min(1).max(60),
    lat: z.number().min(-90).max(90),
    lng: z.number().min(-180).max(180),
    accuracyM: z.number().min(0).max(100_000).optional(),
    fixTime: z.union([z.string().max(40), z.number()]),
    timeZone: z.string().max(64).refine(isValidTimeZone, 'unknown IANA time zone').optional(),
    idempotencyKey: z.string().regex(/^[A-Za-z0-9_-]{8,64}$/).optional(),
  })
  .strict();

function parse<T>(schema: z.ZodType<T>, data: unknown): T {
  const r = schema.safeParse(data ?? {});
  if (!r.success) {
    throw new ApiError(400, 'invalid_request', 'Request validation failed', {
      details: r.error.issues.map((i) => ({ path: i.path.join('.'), message: i.message })),
    });
  }
  return r.data;
}

function parseFixTime(v: string | number, now: number): number {
  const ms = typeof v === 'number' ? v : /^\d+$/.test(v) ? Number(v) : Date.parse(v);
  if (!Number.isFinite(ms)) throw new ApiError(400, 'invalid_request', 'fixTime must be ISO-8601 or epoch milliseconds');
  if (ms < now - 86_400_000 || ms > now + 5 * 60_000) throw new ApiError(400, 'invalid_request', 'fixTime must be within the last 24 hours');
  return ms;
}

export async function buildApp(deps: AppDeps): Promise<{ app: FastifyInstance; services: Services }> {
  const { cfg, db, log } = deps;
  const now = deps.now ?? Date.now;
  const crypto = new Crypto(cfg.ENCRYPTION_KEY);
  const devices = new DeviceService(db, now);
  const entitlements = new EntitlementService(db, cfg, deps.play, log.child({ mod: 'billing' }), now);
  const limits = new LimitService(db, cfg, crypto, now);
  const optout = new OptOutService(db, crypto, now);
  const telegram = new TelegramService(db, cfg, log.child({ mod: 'telegram' }), now);
  if (deps.telegramSender) telegram.sender = deps.telegramSender;
  const authStore = new EncryptedAuthStore(db, crypto);
  const sessionDeps: SessionDeps | null = deps.socketFactory
    ? {
        db,
        auth: authStore,
        factory: deps.socketFactory,
        log: log.child({ mod: 'wa' }),
        reconnectBaseMs: cfg.WA_RECONNECT_BASE_MS,
        reconnectMaxMs: cfg.WA_RECONNECT_MAX_MS,
        pairingTimeoutMs: cfg.WA_PAIRING_TIMEOUT_MS,
        textRetryMs: cfg.WA_TEXT_RETRY_MS,
      }
    : null;
  const pool = sessionDeps && cfg.WA_POOL_ENABLED ? new PoolManager(db, cfg, sessionDeps, optout, log.child({ mod: 'pool' }), now) : null;
  const userLinks = sessionDeps && cfg.WA_USER_LINK_ENABLED ? new UserLinkManager(db, cfg, sessionDeps, optout, log.child({ mod: 'userwa' })) : null;
  const fetchImpl = deps.fetchImpl ?? (globalThis.fetch as unknown as FetchLike);
  const cloud = new CloudApiClient(cfg, fetchImpl, log.child({ mod: 'cloudapi' }));
  const send = new SendService(db, cfg, limits, optout, pool, userLinks, cloud, telegram, log.child({ mod: 'send' }), now);
  const family = new FamilyService({
    cfg,
    db,
    log: log.child({ mod: 'family' }),
    optout,
    cloud,
    pool,
    ntfy: deps.ntfy ?? new HttpNtfyPublisher(cfg, fetchImpl, log.child({ mod: 'ntfy' })),
    ...(deps.otpSenders ? { otpSenders: deps.otpSenders } : {}),
    now,
  });
  const services: Services = { crypto, devices, entitlements, limits, optout, telegram, pool, userLinks, cloud, send, authStore, family };

  const app = Fastify({
    logger: { ...loggerOptions(cfg.LOG_LEVEL) },
    bodyLimit: 8 * 1024,
    trustProxy: cfg.TRUST_PROXY,
    return503OnClosing: true,
  });

  app.setErrorHandler((err: unknown, req, reply) => {
    if (err instanceof ApiError) {
      if (err.status === 429) reply.header('Retry-After', String(err.extra.retryAfter ?? 60));
      const { retryAfter: _r, ...extra } = err.extra;
      return reply.status(err.status).send({ error: { code: err.code, message: err.message, ...extra } });
    }
    const e = err as { statusCode?: number; code?: string; message?: string };
    if (e.statusCode === 413) return reply.status(413).send({ error: { code: 'invalid_request', message: 'Body too large' } });
    if (e.statusCode && e.statusCode >= 400 && e.statusCode < 500) {
      return reply.status(e.statusCode).send({ error: { code: e.statusCode === 429 ? 'rate_limited' : 'invalid_request', message: e.message ?? 'Bad request' } });
    }
    req.log.error({ err: e.message }, 'unhandled error');
    return reply.status(500).send({ error: { code: 'internal', message: 'Internal error' } });
  });
  app.setNotFoundHandler((_req, reply) => reply.status(404).send({ error: { code: 'not_found', message: 'Not found' } }));

  /**
   * Rate-limit key: the *verified* device id, or the client IP when the request does not carry a
   * valid token. Keying on an unverified UUID from the header would let a client mint a fresh
   * bucket per request, or push a victim device into 429 with a bogus secret.
   */
  const verifiedKey = (req: FastifyRequest, prefix: string): string => {
    if (!req.device && req.headers.authorization) {
      const d = devices.authenticate(req.headers.authorization);
      if (d) req.device = d;
    }
    return req.device ? `${prefix}d:${req.device.id}` : `${prefix}ip:${req.ip}`;
  };
  const ipKey = (prefix: string) => (req: FastifyRequest) => `${prefix}${req.ip}`;

  await app.register(rateLimit, {
    global: true,
    max: cfg.REQUESTS_PER_DEVICE_PER_MINUTE,
    timeWindow: 60_000,
    keyGenerator: (req) => verifiedKey(req, ''),
    errorResponseBuilder: (_req, ctx) => new ApiError(429, 'rate_limited', 'Too many requests', { retryAfter: Math.ceil(ctx.ttl / 1000) }),
  });

  const auth = async (req: FastifyRequest) => {
    if (req.device) return; // already verified by the rate-limit key generator
    const d = devices.authenticate(req.headers.authorization);
    if (!d) throw new ApiError(401, 'unauthorized', 'Missing or invalid device token');
    req.device = d;
  };
  const webhookLimit = { max: cfg.WEBHOOK_REQUESTS_PER_IP_PER_MINUTE, timeWindow: 60_000 };
  const billingPerIp = new WindowLimiter(cfg.BILLING_VERIFY_PER_IP_PER_HOUR, 3_600_000, now);

  app.get('/healthz', { config: { rateLimit: false } }, async () => ({ ok: true }));

  // No auth: lets the paywall hide switched-off features before the install has registered.
  // `promo` (null when off) lets the app say "Free during testing" and hide purchase buttons.
  app.get('/v1/features', async () => ({ features: send.features(), promo: entitlements.promo() }));

  // ---------- devices ----------
  app.post(
    '/v1/devices',
    { config: { rateLimit: { max: cfg.DEVICE_REGISTRATIONS_PER_IP_PER_HOUR, timeWindow: 3_600_000, keyGenerator: (req: FastifyRequest) => `reg:${req.ip}` } } },
    async (req, reply) => {
      const body = parse(registerBody, req.body);
      return reply.status(201).send(devices.register(body.platform, body.appVersion));
    },
  );

  app.delete('/v1/devices/me', { preHandler: auth }, async (req, reply) => {
    const id = req.device!.id;
    send.forgetDevice(id); // cancel queued pool jobs first so nothing goes out after the 204
    await userLinks?.unlink(id).catch(() => undefined);
    devices.wipe(id);
    return reply.status(204).send();
  });

  app.get('/v1/me', { preHandler: auth }, async (req) => {
    const id = req.device!.id;
    const eff = entitlements.get(id);
    const routes = send.whatsappRoutes(id, eff.tier);
    const own = userLinks?.statusOf(id);
    const chats = telegram.links(id);
    return {
      deviceId: id,
      tier: eff.tier,
      tierSource: eff.tierSource,
      promo: entitlements.promo(),
      tierExpiresAt: eff.expiresAt,
      productId: eff.productId,
      subscriptionState: eff.subscriptionState,
      features: send.features(),
      channels: {
        whatsapp: {
          available: hasTier(eff.tier, 'basic') && routes.length > 0,
          routes,
          ownNumber: own && own.status !== 'none' ? { status: own.status, phoneMasked: own.phoneMasked } : null,
        },
        telegram: { available: hasTier(eff.tier, 'basic') && telegram.enabled, linked: chats.length > 0, chats },
      },
      limits: {
        perHour: cfg.DEVICE_LIMIT_PER_HOUR,
        perDay: cfg.DEVICE_LIMIT_PER_DAY,
        perRecipientPerHour: cfg.RECIPIENT_LIMIT_PER_HOUR,
        distinctRecipientsPerDay: cfg.DEVICE_MAX_RECIPIENTS_PER_DAY,
      },
    };
  });

  // ---------- billing ----------
  app.post(
    '/v1/billing/verify',
    {
      preHandler: auth,
      config: {
        rateLimit: {
          max: cfg.BILLING_VERIFY_PER_DEVICE_PER_HOUR,
          timeWindow: 3_600_000,
          keyGenerator: (req: FastifyRequest) => verifiedKey(req, 'bill:'),
        },
      },
    },
    async (req) => {
    const retry = billingPerIp.hit(req.ip);
    if (retry) throw new ApiError(429, 'rate_limited', 'Too many verification attempts', { retryAfter: retry });
    const body = parse(verifyBody, req.body);
    return entitlements.verify(req.device!.id, body.productId, body.purchaseToken, body.restore ?? false);
    },
  );

  app.post('/v1/billing/rtdn', { bodyLimit: 64 * 1024, config: { rateLimit: { ...webhookLimit, keyGenerator: ipKey('rtdn:') } } }, async (req, reply) => {
    if (cfg.RTDN_AUDIENCE) {
      const m = /^Bearer\s+(.+)$/i.exec(req.headers.authorization ?? '');
      const claims = m && deps.verifyOidc ? await deps.verifyOidc(m[1]!, cfg.RTDN_AUDIENCE).catch(() => null) : null;
      if (!claims || claims.email !== cfg.RTDN_SERVICE_ACCOUNT_EMAIL || claims.email_verified !== true) {
        throw new ApiError(401, 'unauthorized', 'Invalid Pub/Sub token');
      }
    } else if (cfg.RTDN_SHARED_SECRET) {
      const secret = (req.query as { secret?: string })?.secret ?? '';
      if (!safeEqual(secret, cfg.RTDN_SHARED_SECRET)) throw new ApiError(401, 'unauthorized', 'Invalid secret');
    } else {
      throw new ApiError(404, 'not_found', 'Not found');
    }
    const data = (req.body as { message?: { data?: string } })?.message?.data;
    if (!data) return reply.status(204).send();
    let n: any;
    try {
      n = JSON.parse(Buffer.from(data, 'base64').toString('utf8'));
    } catch {
      return reply.status(204).send(); // malformed: ack so Pub/Sub stops retrying
    }
    if (n?.packageName && n.packageName !== cfg.PLAY_PACKAGE_NAME) return reply.status(204).send();
    const token = n?.subscriptionNotification?.purchaseToken;
    const voided = n?.voidedPurchaseNotification?.purchaseToken;
    if (typeof voided === 'string') entitlements.revokeByToken(voided);
    if (typeof token === 'string') {
      try {
        await entitlements.refreshByToken(token);
      } catch (err) {
        // Let Pub/Sub retry on upstream failures.
        if (err instanceof ApiError && err.status === 502) return reply.status(503).send();
        throw err;
      }
    }
    return reply.status(204).send();
  });

  // ---------- send ----------
  app.post('/v1/send', { preHandler: auth }, async (req) => {
    const b = parse(sendBody, req.body);
    const tier = entitlements.tierOf(req.device!.id);
    const subject = entitlements.subjectOf(req.device!.id);
    return send.send(req.device!, tier, {
      channels: b.channels,
      to: b.to,
      senderName: b.senderName,
      lat: b.lat,
      lng: b.lng,
      accuracyM: b.accuracyM,
      fixTimeMs: parseFixTime(b.fixTime, now()),
      timeZone: b.timeZone,
      idempotencyKey: b.idempotencyKey,
    }, subject);
  });

  app.get('/v1/sends/:sendId', { preHandler: auth }, async (req) => {
    const { sendId } = req.params as { sendId: string };
    const r = send.getPending(req.device!.id, sendId);
    if (!r) throw new ApiError(404, 'not_found', 'Unknown or expired sendId');
    return r;
  });

  // ---------- WhatsApp own number (Pro) ----------
  const needUserLinks = () => {
    if (!userLinks) throw new ApiError(503, 'unavailable', 'Own-number linking is not enabled on this server');
    return userLinks;
  };
  app.post('/v1/whatsapp/link', { preHandler: auth }, async (req) => {
    // Remote kill switch. GET and DELETE stay available so an existing link can still be seen and removed.
    if (!cfg.FEATURE_WA_OWN_LINK) {
      throw new ApiError(403, 'feature_disabled', 'Linking your own WhatsApp is not available right now', { feature: 'waOwnLink' });
    }
    requireTier(entitlements.tierOf(req.device!.id), 'pro');
    const b = parse(linkWaBody, req.body);
    const r = await needUserLinks().link(req.device!.id, b.phoneNumber);
    return { status: 'pairing', ...r };
  });
  app.get('/v1/whatsapp/link', { preHandler: auth }, async (req) => {
    if (!userLinks) return { status: 'none', phoneMasked: null };
    return userLinks.statusOf(req.device!.id);
  });
  app.delete('/v1/whatsapp/link', { preHandler: auth }, async (req, reply) => {
    await userLinks?.unlink(req.device!.id);
    return reply.status(204).send();
  });

  // ---------- WhatsApp Cloud API webhook ----------
  app.get('/v1/whatsapp/cloud/webhook', { config: { rateLimit: { ...webhookLimit, keyGenerator: ipKey('wah:') } } }, async (req, reply) => {
    const q = req.query as Record<string, string | undefined>;
    if (cfg.WA_CLOUD_VERIFY_TOKEN && q['hub.mode'] === 'subscribe' && safeEqual(q['hub.verify_token'] ?? '', cfg.WA_CLOUD_VERIFY_TOKEN)) {
      return reply.type('text/plain').send(q['hub.challenge'] ?? '');
    }
    return reply.status(403).send({ error: { code: 'forbidden', message: 'Verification failed' } });
  });

  const CLOUD_WEBHOOK_BODY_LIMIT = 256 * 1024;
  await app.register(async (inst) => {
    // Reject before buffering when the endpoint is off or the signature header is missing or
    // malformed, and only JSON-parse bodies whose HMAC checks out.
    inst.addHook('onRequest', async (req) => {
      if (!cfg.WA_CLOUD_APP_SECRET) throw new ApiError(404, 'not_found', 'Not found');
      const sig = req.headers['x-hub-signature-256'];
      if (typeof sig !== 'string' || !/^sha256=[0-9a-f]{64}$/i.test(sig)) throw new ApiError(401, 'unauthorized', 'Bad signature');
    });
    inst.addContentTypeParser('application/json', { parseAs: 'buffer', bodyLimit: CLOUD_WEBHOOK_BODY_LIMIT }, (req, body, done) => {
      const buf = body as Buffer;
      if (!verifyHubSignature(cfg.WA_CLOUD_APP_SECRET!, buf, req.headers['x-hub-signature-256'] as string)) {
        done(new ApiError(401, 'unauthorized', 'Bad signature'), undefined);
        return;
      }
      req.rawBody = buf;
      try {
        done(null, JSON.parse(buf.toString('utf8') || '{}'));
      } catch (e) {
        (e as { statusCode?: number }).statusCode = 400;
        done(e as Error, undefined);
      }
    });
    inst.post(
      '/v1/whatsapp/cloud/webhook',
      { bodyLimit: CLOUD_WEBHOOK_BODY_LIMIT, config: { rateLimit: { ...webhookLimit, keyGenerator: ipKey('wa:') } } },
      async (req, reply) => {
      if (!req.rawBody) return reply.status(401).send({ error: { code: 'unauthorized', message: 'Bad signature' } });
      for (const k of extractKeywords(req.body)) {
        if (k.keyword === 'STOP') optout.block(k.from, 'cloud_api');
        else optout.unblock(k.from);
      }
      return reply.status(200).send({ ok: true });
      },
    );
  });

  // ---------- Family v2 ----------
  registerFamilyRoutes(app, family, auth, parse);

  // ---------- Telegram ----------
  app.post('/v1/telegram/link', { preHandler: auth }, async (req) => {
    requireTier(entitlements.tierOf(req.device!.id), 'basic');
    return telegram.createLinkCode(req.device!.id);
  });
  app.get('/v1/telegram/link', { preHandler: auth }, async (req) => {
    const chats = telegram.links(req.device!.id);
    return { linked: chats.length > 0, chats };
  });
  app.delete('/v1/telegram/link', { preHandler: auth }, async (req: FastifyRequest, reply: FastifyReply) => {
    const b = parse(tgDeleteBody, req.body ?? {});
    telegram.deleteLinks(req.device!.id, b.chatId);
    return reply.status(204).send();
  });

  return { app, services };
}
