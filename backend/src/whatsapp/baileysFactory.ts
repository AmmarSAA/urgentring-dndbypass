import type { Logger } from 'pino';
import type { SocketFactory, WaSocketLike } from './session.js';

/**
 * Builds the real Baileys socket factory. Imported lazily so tests never touch the network.
 */
export async function createBaileysFactory(log: Logger, baileysLogLevel: string): Promise<SocketFactory> {
  const baileys = await import('@whiskeysockets/baileys');
  const makeWASocket = baileys.makeWASocket;
  const { Browsers, makeCacheableSignalKeyStore, fetchLatestBaileysVersion } = baileys;

  let version: [number, number, number] | undefined;
  try {
    const latest = await fetchLatestBaileysVersion();
    version = latest.version as [number, number, number];
  } catch {
    log.warn('could not fetch latest WhatsApp Web version; using the one bundled with Baileys');
  }

  const waLogger = log.child({ mod: 'baileys' });
  waLogger.level = baileysLogLevel;

  return ({ auth, qrTimeoutMs }) => {
    const sock = makeWASocket({
      ...(version ? { version } : {}),
      // While pairing, keep the first QR/pairing window open for the whole WA_PAIRING_TIMEOUT_MS
      // (Baileys' default is 60 s, then 20 s per ref), so the code we hand out stays usable.
      ...(qrTimeoutMs ? { qrTimeout: qrTimeoutMs } : {}),
      auth: { creds: auth.creds, keys: makeCacheableSignalKeyStore(auth.keys, waLogger as never) },
      logger: waLogger as never,
      browser: Browsers.ubuntu('Chrome'),
      markOnlineOnConnect: false,
      syncFullHistory: false,
      shouldSyncHistoryMessage: () => false,
      generateHighQualityLinkPreview: false,
      getMessage: async () => undefined,
    });
    return sock as unknown as WaSocketLike;
  };
}
