import type { FastifyInstance, FastifyRequest } from 'fastify';
import { z } from 'zod';
import { ApiError, E164 } from './errors.js';
import type { FamilyService } from './services/family/index.js';
import { ENVELOPE_MAX_CHARS, IDEM_KEY } from './services/family/relay.js';

const KEY_ID = /^[A-Za-z0-9_-]{22}$/;
const e164 = z.string().regex(E164, 'must be E.164, e.g. +447700900123');
const envelope = z.string().min(1).max(ENVELOPE_MAX_CHARS * 2);

const startBody = z
  .object({
    phoneNumber: e164,
    channel: z.enum(['whatsapp', 'sms']).default('whatsapp'),
    locale: z.string().regex(/^[A-Za-z]{2,3}([-_][A-Za-z0-9]{2,8})?$/).optional(),
  })
  .strict();
const confirmBody = z
  .object({
    verificationId: z.string().regex(/^vrf_[A-Za-z0-9_-]{22}$/),
    code: z.string().regex(/^\d{6}$/, 'code must be 6 digits'),
    publicKey: z.string().max(64),
    inboxAlerts: z.boolean().optional(),
  })
  .strict();
const keyBody = z.object({ publicKey: z.string().max(64) }).strict();
const lookupBody = z
  .object({
    numbers: z.array(e164).min(1).max(20).refine((a) => new Set(a).size === a.length, 'numbers must be unique'),
    // Sender-bound check for a received message (one number): free, see DirectoryService.senderBound.
    senderKeyId: z.string().regex(KEY_ID).optional(),
  })
  .strict();
const relayBody = z.object({ to: z.string().regex(KEY_ID), envelope, idempotencyKey: z.string().regex(IDEM_KEY) }).strict();
const respondBody = z.object({ decision: z.enum(['accept', 'decline', 'block']), envelope: envelope.optional() }).strict();
const blockBody = z.object({ number: e164 }).strict();
const listQuery = z.object({ dir: z.enum(['in', 'out']).optional() });
const idParam = z.object({ id: z.string().regex(/^req_[A-Za-z0-9_-]{16}$/) });

type Parse = <T>(schema: z.ZodType<T>, data: unknown) => T;

/** /v1/family/* (FAMILY_V2.md section 1). Every endpoint is free; none changes tiers or ChannelGate. */
export function registerFamilyRoutes(
  app: FastifyInstance,
  family: FamilyService,
  auth: (req: FastifyRequest) => Promise<void>,
  parse: Parse,
): void {
  const gated = async (req: FastifyRequest) => {
    await auth(req);
    if (!family.enabled) {
      throw new ApiError(403, 'feature_disabled', 'Family number verification is not available right now', { feature: 'familyV2' });
    }
  };
  const dev = (req: FastifyRequest) => req.device!.id;
  const notFound = () => new ApiError(404, 'not_found', 'Unknown request');

  // GET and DELETE /me stay available when the feature is off, so data can still be seen and removed.
  app.get('/v1/family/me', { preHandler: auth }, async (req) => family.identity.me(dev(req)));
  app.delete('/v1/family/me', { preHandler: auth }, async (req, reply) => {
    family.identity.delete(dev(req));
    return reply.status(204).send();
  });

  app.post('/v1/family/verify/start', { preHandler: gated }, async (req, reply) => {
    const b = parse(startBody, req.body);
    if (b.channel !== 'whatsapp') throw new ApiError(400, 'invalid_request', 'Only channel "whatsapp" is supported for now');
    return reply.status(202).send(await family.identity.start(dev(req), req.ip, b.phoneNumber, b.locale ?? 'en'));
  });
  app.post('/v1/family/verify/confirm', { preHandler: gated }, async (req) => {
    const b = parse(confirmBody, req.body);
    return family.identity.confirm(dev(req), b.verificationId, b.code, b.publicKey, b.inboxAlerts ?? true);
  });
  app.post('/v1/family/key', { preHandler: gated }, async (req) => family.identity.rotateKey(dev(req), parse(keyBody, req.body).publicKey));
  app.post('/v1/family/inbox/rotate', { preHandler: gated }, async (req) => family.identity.rotateInbox(dev(req)));

  app.post('/v1/family/lookup', { preHandler: gated }, async (req) => {
    // Verified check before body validation, so unverified callers learn nothing else.
    family.store.requireVerified(dev(req));
    const b = parse(lookupBody, req.body);
    return family.directory.lookup(dev(req), req.ip, b.numbers, b.senderKeyId);
  });

  app.post('/v1/family/relay', { preHandler: gated }, async (req, reply) => {
    family.store.requireVerified(dev(req));
    const b = parse(relayBody, req.body);
    return reply.status(202).send(await family.relay.relay(dev(req), b.to, b.envelope, b.idempotencyKey));
  });

  app.post('/v1/family/requests', { preHandler: gated }, async (req, reply) => {
    family.store.requireVerified(dev(req));
    const b = parse(relayBody, req.body);
    return reply.status(202).send(await family.requests.create(dev(req), b.to, b.envelope, b.idempotencyKey));
  });
  app.get('/v1/family/requests', { preHandler: gated }, async (req) => family.requests.list(dev(req), parse(listQuery, req.query).dir));
  app.post('/v1/family/requests/:id/respond', { preHandler: gated }, async (req) => {
    const p = listOrThrow(idParam, req.params, notFound);
    const b = parse(respondBody, req.body);
    return family.requests.respond(dev(req), p.id, b.decision, b.envelope);
  });
  app.delete('/v1/family/requests/:id', { preHandler: gated }, async (req, reply) => {
    family.store.requireVerified(dev(req));
    family.requests.cancel(dev(req), listOrThrow(idParam, req.params, notFound).id);
    return reply.status(204).send();
  });

  app.get('/v1/family/blocks', { preHandler: gated }, async (req) => family.requests.blockCount(dev(req)));
  app.post('/v1/family/blocks', { preHandler: gated }, async (req, reply) => {
    family.requests.addBlock(dev(req), parse(blockBody, req.body).number);
    return reply.status(204).send();
  });
  app.delete('/v1/family/blocks', { preHandler: gated }, async (req, reply) => {
    family.requests.removeBlock(dev(req), parse(blockBody, req.body).number);
    return reply.status(204).send();
  });
}

function listOrThrow<T>(schema: z.ZodType<T>, data: unknown, err: () => ApiError): T {
  const r = schema.safeParse(data);
  if (!r.success) throw err();
  return r.data;
}
