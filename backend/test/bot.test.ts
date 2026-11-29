import { afterEach, describe, expect, it, vi } from 'vitest';
import pino from 'pino';
import { createTelegramBot } from '../src/telegram/bot.js';
import { playApiFromPublisher, PlayUpstreamError, type PublisherLike } from '../src/billing/play.js';
import { makeTestApp, register, type TestApp } from './helpers.js';

let t: TestApp;
afterEach(async () => {
  t?.services.pool?.stop();
  await t?.app.close();
});

const botInfo = {
  id: 999,
  is_bot: true,
  first_name: 'Urgent Ring',
  username: 'UrgentRingBot',
  can_join_groups: true,
  can_read_all_group_messages: false,
  supports_inline_queries: false,
  can_connect_to_business: false,
  has_main_web_app: false,
} as never;

let updateId = 1;
function cmd(text: string, chat: Record<string, unknown>, fromId = 5) {
  const name = text.split(' ')[0]!;
  return {
    update_id: updateId++,
    message: {
      message_id: updateId,
      date: Math.floor(Date.now() / 1000),
      chat,
      from: { id: fromId, is_bot: false, first_name: 'Sam' },
      text,
      entities: [{ type: 'bot_command', offset: 0, length: name.length }],
    },
  } as never;
}

async function setup() {
  t = await makeTestApp();
  const rt = createTelegramBot(t.cfg, t.services.telegram, pino({ level: 'silent' }), undefined, { botInfo });
  const replies: { chatId: unknown; text: string }[] = [];
  let memberStatus = 'member';
  rt.bot.api.config.use(async (_prev, method, payload) => {
    const p = payload as { chat_id?: unknown; text?: string };
    if (method === 'sendMessage') replies.push({ chatId: p.chat_id, text: p.text ?? '' });
    if (method === 'getChatMember') return { ok: true, result: { status: memberStatus, user: { id: 5, is_bot: false, first_name: 'Sam' } } } as never;
    return { ok: true, result: true } as never;
  });
  const d = await register(t);
  t.services.entitlements.grant(d.deviceId, 'basic', 30);
  const newCode = async () => (await t.app.inject({ method: 'POST', url: '/v1/telegram/link', headers: d.auth })).json().code as string;
  return { rt, replies, d, newCode, setMember: (s: string) => (memberStatus = s) };
}

const privateChat = { id: 777, type: 'private', first_name: 'Sam' };
const group = { id: -100123, type: 'supergroup', title: 'Family' };

describe('telegram bot', () => {
  it('links a private chat with /start <code>', async () => {
    const { rt, replies, d, newCode } = await setup();
    await rt.bot.handleUpdate(cmd(`/start ${await newCode()}`, privateChat));
    expect(replies.at(-1)!.text).toMatch(/^Linked/);
    expect(t.services.telegram.links(d.deviceId)).toEqual([{ chatId: '777', type: 'private' }]);
  });

  it('refuses /start <code> in groups but accepts /link@Bot <code>', async () => {
    const { rt, replies, d, newCode } = await setup();
    const code = await newCode();
    await rt.bot.handleUpdate(cmd(`/start ${code}`, group));
    expect(replies.at(-1)!.text).toBe('In groups, use /link <code>.');
    expect(t.services.telegram.links(d.deviceId)).toEqual([]);

    await rt.bot.handleUpdate(cmd(`/link@UrgentRingBot ${code}`, group));
    expect(replies.at(-1)!.text).toMatch(/^Linked/);
    expect(t.services.telegram.links(d.deviceId)).toEqual([{ chatId: '-100123', type: 'supergroup' }]);
  });

  it('/unlink in a group requires an admin', async () => {
    const { rt, replies, d, newCode, setMember } = await setup();
    await rt.bot.handleUpdate(cmd(`/link ${await newCode()}`, group));
    setMember('member');
    await rt.bot.handleUpdate(cmd('/unlink', group));
    expect(replies.at(-1)!.text).toBe('Only group admins can unlink this chat.');
    expect(t.services.telegram.links(d.deviceId)).toHaveLength(1);

    setMember('administrator');
    await rt.bot.handleUpdate(cmd('/unlink', group));
    expect(replies.at(-1)!.text).toMatch(/unlinked/);
    expect(t.services.telegram.links(d.deviceId)).toEqual([]);
  });

  it('/unlink in a private chat needs no admin check', async () => {
    const { rt, replies, d, newCode } = await setup();
    await rt.bot.handleUpdate(cmd(`/start ${await newCode()}`, privateChat));
    await rt.bot.handleUpdate(cmd('/unlink', privateChat));
    expect(replies.at(-1)!.text).toMatch(/unlinked/);
    expect(t.services.telegram.links(d.deviceId)).toEqual([]);
  });
});

describe('Google Play client mapping', () => {
  function stub(get: () => Promise<{ data: unknown }>, ack: () => Promise<unknown> = async () => ({})) {
    const api: PublisherLike = {
      purchases: { subscriptionsv2: { get: vi.fn(get) }, subscriptions: { acknowledge: vi.fn(ack) } },
    };
    return { api, play: playApiFromPublisher(api, 'com.dndbypass.urgentring') };
  }

  it('returns the purchase, maps 400/404/410 to null and other errors to PlayUpstreamError', async () => {
    const ok = stub(async () => ({ data: { subscriptionState: 'SUBSCRIPTION_STATE_ACTIVE' } }));
    expect(await ok.play.getSubscriptionV2('tok')).toEqual({ subscriptionState: 'SUBSCRIPTION_STATE_ACTIVE' });
    expect(ok.api.purchases.subscriptionsv2.get).toHaveBeenCalledWith({ packageName: 'com.dndbypass.urgentring', token: 'tok' });
    for (const code of [400, 404, 410]) {
      const s = stub(async () => Promise.reject(Object.assign(new Error('x'), { code })));
      expect(await s.play.getSubscriptionV2('tok')).toBeNull();
    }
    const down = stub(async () => Promise.reject(Object.assign(new Error('x'), { code: 503 })));
    await expect(down.play.getSubscriptionV2('tok')).rejects.toBeInstanceOf(PlayUpstreamError);
  });

  it('acknowledges with the product id and wraps failures', async () => {
    const s = stub(async () => ({ data: {} }));
    await s.play.acknowledge('urgentring_pro_monthly', 'tok');
    expect(s.api.purchases.subscriptions.acknowledge).toHaveBeenCalledWith({
      packageName: 'com.dndbypass.urgentring',
      subscriptionId: 'urgentring_pro_monthly',
      token: 'tok',
      requestBody: {},
    });
    const bad = stub(async () => ({ data: {} }), async () => Promise.reject(Object.assign(new Error('x'), { code: 500 })));
    await expect(bad.play.acknowledge('p', 'tok')).rejects.toBeInstanceOf(PlayUpstreamError);
  });
});
