import { describe, expect, it } from 'vitest';
import { Writable } from 'node:stream';
import pino from 'pino';
import {
  buildTelegramText,
  buildWhatsAppText,
  cloudTemplateParams,
  normalizeSenderName,
  parseOptKeyword,
  senderNameProblem,
} from '../src/services/message.js';
import { loggerOptions } from '../src/logger.js';

const fixTimeMs = Date.UTC(2026, 10, 23, 14, 5, 9);

describe('message builder', () => {
  it('builds the fixed WhatsApp text', () => {
    expect(buildWhatsAppText('Alex', { lat: 40.712776, lng: -74.005974, accuracyM: 12.4, fixTimeMs })).toBe(
      'Alex missed your call. Their location: https://maps.google.com/?q=40.71278,-74.00597 (±12 m, 14:05 UTC). ' +
        'Sent automatically by Urgent Ring. Reply STOP to stop these messages.',
    );
  });

  it('formats time in the given zone and omits missing accuracy', () => {
    const t = buildWhatsAppText('Alex', { lat: 1, lng: 2, fixTimeMs, timeZone: 'America/New_York' });
    expect(t).toContain('(09:05)');
    expect(t).not.toContain('±');
  });

  it('telegram variant and template params', () => {
    expect(buildTelegramText('Alex', { lat: 1, lng: 2, fixTimeMs })).toBe(
      'Urgent Ring: Alex missed a call. Location: https://maps.google.com/?q=1.00000,2.00000 (14:05 UTC).',
    );
    const [name, link] = cloudTemplateParams('Alex', { lat: 1, lng: 2, accuracyM: 5, fixTimeMs });
    expect(name).toBe('Alex');
    expect(link).toBe('https://maps.google.com/?q=1.00000,2.00000 (±5 m, 14:05 UTC)');
    expect(link).not.toMatch(/[\n\t]/);
  });

  it('rejects sender names that could carry spam', () => {
    expect(senderNameProblem('Alex')).toBeNull();
    expect(senderNameProblem("Mary-Jane O'Neil (Mum)")).toBeNull();
    expect(senderNameProblem('José Ñúñez')).toBeNull();
    expect(senderNameProblem('J. Smith')).toBeNull();
    expect(senderNameProblem('win.com')).not.toBeNull();
    expect(senderNameProblem('visit bit.ly now')).not.toBeNull();
    expect(senderNameProblem('call 5551234')).not.toBeNull();
    expect(senderNameProblem('a@b')).not.toBeNull();
    expect(senderNameProblem('https://x')).not.toBeNull();
    expect(senderNameProblem('x'.repeat(41))).not.toBeNull();
    // Split, full-width and Arabic-Indic digits all count toward the digit cap.
    expect(senderNameProblem('Call 0800 123 456')).not.toBeNull();
    expect(senderNameProblem('(0800) 123-4567')).not.toBeNull();
    expect(senderNameProblem('Call ０８００１２３')).not.toBeNull();
    expect(senderNameProblem('Call ٠٨٠٠١٢٣')).not.toBeNull();
    expect(senderNameProblem('Agent 007')).toBeNull();
    // Spaced-out domains.
    expect(senderNameProblem('evil. com')).not.toBeNull();
    expect(senderNameProblem('evil . co')).not.toBeNull();
    expect(senderNameProblem('Dr. Smith')).toBeNull();
    expect(senderNameProblem('J. R. Lee')).toBeNull();
    expect(senderNameProblem(normalizeSenderName('  Alex \n  Smith '))).toBeNull();
    expect(normalizeSenderName('  Alex \n  Smith ')).toBe('Alex Smith');
  });

  it('parses opt keywords', () => {
    expect(parseOptKeyword(' stop ')).toBe('STOP');
    expect(parseOptKeyword('Start')).toBe('START');
    expect(parseOptKeyword('please stop')).toBeNull();
    expect(parseOptKeyword(undefined)).toBeNull();
  });
});

describe('logger redaction', () => {
  it('never writes coordinates, numbers or tokens', () => {
    const lines: string[] = [];
    const stream = new Writable({
      write(chunk, _enc, cb) {
        lines.push(chunk.toString());
        cb();
      },
    });
    const log = pino(loggerOptions('info'), stream);
    log.info({ lat: 40.7, lng: -74, to: '+15551234567', purchaseToken: 'tok', body: { lat: 1, phoneNumber: '+447700900123' }, x: { code: 'K7Q' } }, 'hi');
    const out = lines.join('');
    expect(out).not.toContain('40.7');
    expect(out).not.toContain('+15551234567');
    expect(out).not.toContain('+447700900123');
    expect(out).not.toContain('"tok"');
    expect(out).not.toContain('K7Q');
    expect(out).toContain('[redacted]');
  });
});
