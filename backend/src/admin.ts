import Fastify, { type FastifyInstance } from 'fastify';
import { z } from 'zod';
import type { Config } from './config.js';
import { safeEqual } from './crypto.js';
import { E164 } from './errors.js';
import type { Services } from './app.js';

/**
 * Operator API. Bound to 127.0.0.1:ADMIN_PORT only (never published/proxied) and requires
 * Authorization: Bearer ADMIN_TOKEN. Used by `npm run pool` / `npm run admin`.
 */
export function buildAdminApp(cfg: Config, svc: Services): FastifyInstance {
  const app = Fastify({ logger: false, bodyLimit: 4096 });

  app.addHook('onRequest', async (req, reply) => {
    const m = /^Bearer\s+(.+)$/i.exec(req.headers.authorization ?? '');
    if (!cfg.ADMIN_TOKEN || !m || !safeEqual(m[1]!, cfg.ADMIN_TOKEN)) {
      return reply.status(401).send({ error: 'unauthorized' });
    }
  });

  const phoneParam = z.object({ phone: z.string().regex(E164) });

  app.get('/admin/pool', async () => ({
    numbers: svc.pool?.health() ?? [],
    queueLength: svc.pool?.queueLength ?? 0,
    poolEnabled: !!svc.pool,
  }));

  app.post('/admin/pool', async (req, reply) => {
    if (!svc.pool) return reply.status(503).send({ error: 'pool disabled (WA_POOL_ENABLED=false)' });
    const p = phoneParam.safeParse(req.body);
    if (!p.success) return reply.status(400).send({ error: 'phone must be E.164, e.g. +447700900123' });
    try {
      const pairingCode = await svc.pool.add(p.data.phone);
      return { phone: p.data.phone, pairingCode, expiresInSec: Math.round(cfg.WA_PAIRING_TIMEOUT_MS / 1000) };
    } catch (err) {
      return reply.status(409).send({ error: (err as Error).message });
    }
  });

  app.get('/admin/pool/:phone', async (req, reply) => {
    const p = phoneParam.safeParse(req.params);
    if (!p.success) return reply.status(400).send({ error: 'bad phone' });
    const status = svc.pool?.status(p.data.phone) ?? null;
    if (!status) return reply.status(404).send({ error: 'not found' });
    return { phone: p.data.phone, status };
  });

  app.delete('/admin/pool/:phone', async (req, reply) => {
    const p = phoneParam.safeParse(req.params);
    if (!p.success) return reply.status(400).send({ error: 'bad phone' });
    const removed = (await svc.pool?.remove(p.data.phone)) ?? false;
    return reply.status(removed ? 200 : 404).send({ removed });
  });

  app.post('/admin/grant', async (req, reply) => {
    const p = z
      .object({ deviceId: z.string().uuid(), tier: z.enum(['basic', 'pro']), days: z.number().int().min(1).max(3650) })
      .safeParse(req.body);
    if (!p.success) return reply.status(400).send({ error: 'deviceId (uuid), tier (basic|pro), days required' });
    if (!svc.devices.get(p.data.deviceId)) return reply.status(404).send({ error: 'unknown device' });
    svc.entitlements.grant(p.data.deviceId, p.data.tier, p.data.days);
    return svc.entitlements.get(p.data.deviceId);
  });

  return app;
}
