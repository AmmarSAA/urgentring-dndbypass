import { Bot, webhookCallback, type Context } from 'grammy';

type BotInfo = NonNullable<NonNullable<ConstructorParameters<typeof Bot>[1]>['botInfo']>;
import type { FastifyInstance } from 'fastify';
import type { Logger } from 'pino';
import type { Config } from '../config.js';
import type { TelegramService } from './service.js';

export const TELEGRAM_WEBHOOK_PATH = '/v1/telegram/webhook';

const HELP =
  'Urgent Ring sends your location here when you miss an urgent call.\n\n' +
  'To link: in the Urgent Ring app open Settings > Telegram and tap "Link". ' +
  'In a group, add this bot and send /link <code>.\n/unlink removes this chat.';

export interface TelegramRuntime {
  start(): Promise<void>;
  stop(): Promise<void>;
  /** Exposed for tests (feed updates with bot.handleUpdate). */
  bot: Bot;
}

/** Telegram's id for "GroupAnonymousBot", the sender shown for anonymous group admins. */
const GROUP_ANONYMOUS_BOT = 1087968824;

/** In groups only admins may unlink, so one member cannot silently switch off the alerts. */
async function mayUnlink(ctx: Context): Promise<boolean> {
  if (ctx.chat?.type === 'private') return true;
  const msg = ctx.message;
  if (msg?.sender_chat && msg.sender_chat.id === ctx.chat?.id) return true; // anonymous admin posting as the group
  if (!ctx.from || ctx.from.id === GROUP_ANONYMOUS_BOT) return false;
  const member = await ctx.getChatMember(ctx.from.id).catch(() => null);
  return member?.status === 'creator' || member?.status === 'administrator';
}

/** Wires the shared grammY bot to the TelegramService. */
export function createTelegramBot(
  cfg: Config,
  svc: TelegramService,
  log: Logger,
  app?: FastifyInstance,
  opts: { botInfo?: BotInfo } = {},
): TelegramRuntime {
  const bot = new Bot(cfg.TELEGRAM_BOT_TOKEN!, opts.botInfo ? { botInfo: opts.botInfo } : {});
  svc.sender = {
    sendLocation: (chatId, lat, lng, other) => bot.api.sendLocation(chatId, lat, lng, other ?? {}),
    sendMessage: (chatId, text) => bot.api.sendMessage(chatId, text, { link_preview_options: { is_disabled: false } }),
  };

  bot.command('start', async (ctx) => {
    const code = (ctx.match ?? '').toString().trim();
    if (!code) return void (await ctx.reply(HELP));
    if (ctx.chat.type !== 'private') return void (await ctx.reply('In groups, use /link <code>.'));
    const reply = svc.redeem(String(ctx.chat.id), ctx.chat.type, code);
    if (reply) await ctx.reply(reply);
  });

  bot.command('link', async (ctx) => {
    const code = (ctx.match ?? '').toString().trim();
    if (!code) return void (await ctx.reply('Usage: /link <code from the Urgent Ring app>'));
    const reply = svc.redeem(String(ctx.chat.id), ctx.chat.type, code);
    if (reply) await ctx.reply(reply);
  });

  bot.command('unlink', async (ctx) => {
    if (!(await mayUnlink(ctx))) return void (await ctx.reply('Only group admins can unlink this chat.'));
    const n = svc.unlinkChat(String(ctx.chat.id));
    await ctx.reply(n ? 'This chat is unlinked. Urgent Ring will no longer post here.' : 'This chat was not linked.');
  });

  bot.command('help', (ctx) => ctx.reply(HELP));

  bot.catch((err) => log.warn({ err: err.message?.slice(0, 160) }, 'telegram handler error'));

  if (cfg.TELEGRAM_MODE === 'webhook' && app) {
    const handler = webhookCallback(bot, 'fastify', { secretToken: cfg.TELEGRAM_WEBHOOK_SECRET!, onTimeout: 'return' });
    // Updates arrive from a handful of Telegram IPs: give the route its own generous IP bucket
    // instead of sharing the global 120/min one. grammY rejects requests without the secret token.
    app.post(
      TELEGRAM_WEBHOOK_PATH,
      { bodyLimit: 256 * 1024, config: { rateLimit: { max: 3000, timeWindow: 60_000, keyGenerator: (req: { ip: string }) => `tg:${req.ip}` } } },
      handler as never,
    );
  }

  return {
    async start() {
      if (cfg.TELEGRAM_MODE === 'webhook') {
        await bot.init();
        await bot.api.setWebhook(`${cfg.PUBLIC_BASE_URL!.replace(/\/$/, '')}${TELEGRAM_WEBHOOK_PATH}`, {
          secret_token: cfg.TELEGRAM_WEBHOOK_SECRET!,
          allowed_updates: ['message'],
          drop_pending_updates: true,
        });
        log.info('telegram webhook registered');
      } else {
        await bot.api.deleteWebhook({ drop_pending_updates: true }).catch(() => undefined);
        void bot
          .start({ drop_pending_updates: true, allowed_updates: ['message'], onStart: () => log.info('telegram long polling started') })
          .catch((err) => log.error({ err: (err as Error).message }, 'telegram polling stopped'));
      }
    },
    async stop() {
      if (cfg.TELEGRAM_MODE === 'polling') await bot.stop().catch(() => undefined);
    },
    bot,
  };
}
