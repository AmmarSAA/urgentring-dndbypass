import { join } from 'node:path';
import { OAuth2Client } from 'google-auth-library';
import { buildAdminApp } from './admin.js';
import { buildApp } from './app.js';
import { createGooglePlayApi } from './billing/play.js';
import { loadConfig } from './config.js';
import { openDb } from './db.js';
import { createLogger } from './logger.js';
import { createTelegramBot, type TelegramRuntime } from './telegram/bot.js';
import { createBaileysFactory } from './whatsapp/baileysFactory.js';
import type { SocketFactory } from './whatsapp/session.js';

async function main(): Promise<void> {
  const cfg = loadConfig();
  const log = createLogger(cfg.LOG_LEVEL);
  const db = openDb(join(cfg.DATA_DIR, 'urgentring.db'));

  const play = await createGooglePlayApi(cfg);
  if (!play) log.warn('PLAY_SERVICE_ACCOUNT_JSON/FILE not set: /v1/billing/verify will return 503');

  let socketFactory: SocketFactory | null = null;
  if (cfg.WA_POOL_ENABLED || cfg.WA_USER_LINK_ENABLED) socketFactory = await createBaileysFactory(log, cfg.BAILEYS_LOG_LEVEL);

  const oidc = new OAuth2Client();
  const { app, services } = await buildApp({
    cfg,
    db,
    log,
    play,
    socketFactory,
    verifyOidc: async (idToken, audience) => {
      const ticket = await oidc.verifyIdToken({ idToken, audience });
      const p = ticket.getPayload();
      return p ? { email: p.email, email_verified: p.email_verified } : null;
    },
  });

  let telegram: TelegramRuntime | null = null;
  if (cfg.TELEGRAM_MODE !== 'off') telegram = createTelegramBot(cfg, services.telegram, log.child({ mod: 'telegram' }), app);

  await app.listen({ host: cfg.HOST, port: cfg.PORT });
  const admin = cfg.ADMIN_TOKEN ? buildAdminApp(cfg, services) : null;
  if (admin) await admin.listen({ host: cfg.ADMIN_HOST, port: cfg.ADMIN_PORT });
  else log.warn('ADMIN_TOKEN not set: admin API and pool CLI are disabled');

  if (cfg.FEATURE_FAMILY_V2) void services.family.checkNtfy();
  if (cfg.OTP_DEV_LOG) log.warn('OTP_DEV_LOG=true: verification codes are written to the log (development only)');
  await services.pool?.restore();
  await services.userLinks?.restore();
  await telegram?.start().catch((err) => log.error({ err: (err as Error).message }, 'telegram failed to start'));

  const maintenance = setInterval(() => {
    try {
      services.send.prune();
      services.telegram.prune();
      services.pool?.prune();
      services.family.prune();
      void services.userLinks?.enforceTier((id) => services.entitlements.tierOf(id) === 'pro');
    } catch (err) {
      log.error({ err: (err as Error).message }, 'maintenance failed');
    }
  }, 15 * 60_000);
  maintenance.unref();

  let shuttingDown = false;
  const shutdown = async (signal: string) => {
    if (shuttingDown) return;
    shuttingDown = true;
    log.info({ signal }, 'shutting down');
    // Must stay below docker-compose stop_grace_period (20s).
    const hard = setTimeout(() => process.exit(1), 15_000);
    hard.unref();
    try {
      clearInterval(maintenance);
      // Stop WhatsApp first: this resolves queued pool jobs ('shutting_down') and pending pairing
      // waits right away, so in-flight /v1/send and /v1/whatsapp/link requests finish quickly and
      // app.close() does not sit on them for SEND_SYNC_WAIT_MS / the 30 s pairing wait.
      services.pool?.stop();
      services.userLinks?.stop();
      await telegram?.stop();
      await app.close();
      await admin?.close();
      db.pragma('wal_checkpoint(TRUNCATE)');
      db.close();
    } finally {
      process.exit(0);
    }
  };
  process.on('SIGTERM', () => void shutdown('SIGTERM'));
  process.on('SIGINT', () => void shutdown('SIGINT'));
  process.on('unhandledRejection', (err) => log.error({ err: (err as Error)?.message }, 'unhandled rejection'));
}

main().catch((err) => {
  // eslint-disable-next-line no-console
  console.error('fatal:', (err as Error).message);
  process.exit(1);
});
