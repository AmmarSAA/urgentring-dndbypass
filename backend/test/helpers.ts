import { vi } from 'vitest';
import pino from 'pino';
import { buildApp, type AppDeps } from '../src/app.js';
import { testConfig } from '../src/config.js';
import { openDb } from '../src/db.js';
import type { PlayApi, SubscriptionPurchaseV2 } from '../src/billing/play.js';
import type { SocketFactory, WaSocketLike } from '../src/whatsapp/session.js';
import type { TelegramSender } from '../src/telegram/service.js';

type Listener = (arg: any) => void;

/** Minimal stand-in for a Baileys WASocket. */
export class FakeSocket implements WaSocketLike {
  private listeners = new Map<string, Listener[]>();
  sent: { jid: string; content: Record<string, any> }[] = [];
  notOnWhatsApp = new Set<string>();
  failSends = false;
  /** Fail only text messages (the location still goes out): simulates a partial send. */
  failText = false;
  delayMs = 0;
  loggedOut = false;
  ended = false;
  ev = {
    on: (event: string, l: Listener) => {
      const arr = this.listeners.get(event) ?? [];
      arr.push(l);
      this.listeners.set(event, arr);
    },
  };
  /** Like Baileys: requesting a code stores creds.me (unregistered) and emits creds.update. */
  requestPairingCode = vi.fn(async (phone: string) => {
    this.authState.creds.me = { id: `${phone}:1@s.whatsapp.net` };
    this.emit('creds.update', { me: this.authState.creds.me });
    return 'ABCD1234';
  });

  constructor(public authState: { creds: { registered?: boolean; me?: unknown } }) {}

  emit(event: string, arg: unknown): void {
    for (const l of this.listeners.get(event) ?? []) l(arg);
  }
  open(): void {
    this.authState.creds.registered = true;
    this.emit('creds.update', {});
    this.emit('connection.update', { connection: 'open' });
  }
  close(statusCode: number): void {
    this.emit('connection.update', { connection: 'close', lastDisconnect: { error: { output: { statusCode } } } });
  }
  async onWhatsApp(...ids: string[]) {
    return ids.map((d) => ({ jid: `${d}@s.whatsapp.net`, exists: !this.notOnWhatsApp.has(d) }));
  }
  async sendMessage(jid: string, content: Record<string, unknown>) {
    if (this.delayMs) await new Promise((r) => setTimeout(r, this.delayMs));
    if (this.failSends) throw new Error('boom');
    if (this.failText && 'text' in content) throw new Error('text boom');
    this.sent.push({ jid, content });
    return {};
  }
  async logout() {
    this.loggedOut = true;
  }
  end() {
    this.ended = true;
  }
}

export function fakeFactory() {
  const sockets: FakeSocket[] = [];
  const factory: SocketFactory = ({ auth }) => {
    const s = new FakeSocket(auth as never);
    sockets.push(s);
    // Baileys emits a QR (pairing possible) shortly after connecting when not registered.
    setImmediate(() => {
      if (!auth.creds.registered) s.emit('connection.update', { connection: 'connecting', qr: 'qr-data' });
    });
    return s;
  };
  return { factory, sockets, last: () => sockets[sockets.length - 1]! };
}

export function fakePlay(subs: Record<string, SubscriptionPurchaseV2 | null> = {}) {
  const acknowledge = vi.fn(async () => undefined);
  const api: PlayApi = {
    getSubscriptionV2: vi.fn(async (token: string) => (token in subs ? subs[token]! : null)),
    acknowledge,
  };
  return { api, subs, acknowledge };
}

export function activeSub(productId: string, opts: Partial<SubscriptionPurchaseV2> = {}, days = 30): SubscriptionPurchaseV2 {
  return {
    subscriptionState: 'SUBSCRIPTION_STATE_ACTIVE',
    acknowledgementState: 'ACKNOWLEDGEMENT_STATE_PENDING',
    lineItems: [{ productId, expiryTime: new Date(Date.now() + days * 86_400_000).toISOString(), autoRenewingPlan: { autoRenewEnabled: true } }],
    ...opts,
  };
}

export function fakeTelegram() {
  const calls: { type: 'location' | 'message'; chatId: string; args: unknown[] }[] = [];
  const sender: TelegramSender = {
    sendLocation: vi.fn(async (chatId: string, lat: number, lng: number, other?: unknown) => {
      calls.push({ type: 'location', chatId, args: [lat, lng, other] });
    }),
    sendMessage: vi.fn(async (chatId: string, text: string) => {
      calls.push({ type: 'message', chatId, args: [text] });
    }),
  };
  return { sender, calls };
}

export async function makeTestApp(opts: { env?: Record<string, string>; deps?: Partial<AppDeps> } = {}) {
  const cfg = testConfig({ TELEGRAM_MODE: 'polling', TELEGRAM_BOT_TOKEN: '1:x', TELEGRAM_BOT_USERNAME: 'UrgentRingBot', ...opts.env });
  const db = openDb(':memory:');
  const log = pino({ level: 'silent' });
  const wa = fakeFactory();
  const play = fakePlay();
  const tg = fakeTelegram();
  const fetchImpl = vi.fn(async (_url: string, _init: unknown): Promise<{ ok: boolean; status: number; json: () => Promise<unknown> }> => ({
    ok: true,
    status: 200,
    json: async () => ({ messages: [{ id: 'wamid.x' }] }),
  }));
  const { app, services } = await buildApp({
    cfg,
    db,
    log,
    play: play.api,
    socketFactory: wa.factory,
    fetchImpl,
    telegramSender: tg.sender,
    ...opts.deps,
  });
  await app.ready();
  return { app, services, db, cfg, wa, play, tg, fetchImpl };
}

export type TestApp = Awaited<ReturnType<typeof makeTestApp>>;

export async function register(t: TestApp) {
  const res = await t.app.inject({ method: 'POST', url: '/v1/devices', payload: { platform: 'android' } });
  const body = res.json() as { deviceId: string; token: string };
  return { ...body, auth: { authorization: `Bearer ${body.token}` } };
}

export async function addOpenPoolNumber(t: TestApp, phone: string) {
  const code = await t.services.pool!.add(phone);
  const sock = t.wa.last();
  sock.open();
  return { code, sock };
}

export function sendPayload(over: Record<string, unknown> = {}) {
  return {
    channels: ['whatsapp'],
    to: '+15551234567',
    senderName: 'Alex',
    lat: 40.712776,
    lng: -74.005974,
    accuracyM: 12.4,
    fixTime: new Date().toISOString(),
    ...over,
  };
}
