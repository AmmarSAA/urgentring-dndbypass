import { readFileSync } from 'node:fs';
import type { Config } from '../config.js';

/** Subset of androidpublisher v3 SubscriptionPurchaseV2 that we use. */
export interface SubscriptionPurchaseV2 {
  subscriptionState?: string | null;
  acknowledgementState?: string | null;
  linkedPurchaseToken?: string | null;
  testPurchase?: object | null;
  externalAccountIdentifiers?: { obfuscatedExternalAccountId?: string | null } | null;
  lineItems?: Array<{
    productId?: string | null;
    expiryTime?: string | null;
    autoRenewingPlan?: { autoRenewEnabled?: boolean | null } | null;
  }> | null;
}

export interface PlayApi {
  /** Returns null when Google says the token is unknown/invalid (400/404/410). Throws on other errors. */
  getSubscriptionV2(purchaseToken: string): Promise<SubscriptionPurchaseV2 | null>;
  acknowledge(productId: string, purchaseToken: string): Promise<void>;
}

export class PlayUpstreamError extends Error {}

/** Real implementation backed by @googleapis/androidpublisher (purchases.subscriptionsv2.get). */
export async function createGooglePlayApi(cfg: Config): Promise<PlayApi | null> {
  let credentials: Record<string, unknown> | undefined;
  if (cfg.PLAY_SERVICE_ACCOUNT_JSON) credentials = JSON.parse(cfg.PLAY_SERVICE_ACCOUNT_JSON);
  else if (cfg.PLAY_SERVICE_ACCOUNT_FILE) credentials = JSON.parse(readFileSync(cfg.PLAY_SERVICE_ACCOUNT_FILE, 'utf8'));
  else return null;

  const { androidpublisher, auth } = await import('@googleapis/androidpublisher');
  const client = new auth.GoogleAuth({
    credentials: credentials as never,
    scopes: ['https://www.googleapis.com/auth/androidpublisher'],
  });
  const api = androidpublisher({ version: 'v3', auth: client });
  return playApiFromPublisher(api as unknown as PublisherLike, cfg.PLAY_PACKAGE_NAME);
}

/** The slice of the androidpublisher v3 client we call (lets tests stub it). */
export interface PublisherLike {
  purchases: {
    subscriptionsv2: { get(p: { packageName: string; token: string }): Promise<{ data: unknown }> };
    subscriptions: {
      acknowledge(p: { packageName: string; subscriptionId: string; token: string; requestBody: object }): Promise<unknown>;
    };
  };
}

/** Maps Google errors: 400/404/410 = unknown token (null), anything else = PlayUpstreamError. */
export function playApiFromPublisher(api: PublisherLike, packageName: string): PlayApi {
  return {
    async getSubscriptionV2(token) {
      try {
        const res = await api.purchases.subscriptionsv2.get({ packageName, token });
        return res.data as SubscriptionPurchaseV2;
      } catch (err) {
        const status = (err as { code?: number; status?: number }).code ?? (err as { status?: number }).status;
        if (status === 400 || status === 404 || status === 410) return null;
        throw new PlayUpstreamError(`Play API error ${status ?? 'unknown'}`);
      }
    },
    async acknowledge(productId, token) {
      try {
        await api.purchases.subscriptions.acknowledge({ packageName, subscriptionId: productId, token, requestBody: {} });
      } catch (err) {
        const status = (err as { code?: number }).code;
        throw new PlayUpstreamError(`Play acknowledge error ${status ?? 'unknown'}`);
      }
    },
  };
}
