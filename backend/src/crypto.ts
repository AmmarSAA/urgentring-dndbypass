import { createCipheriv, createDecipheriv, createHash, createHmac, hkdfSync, randomBytes, randomInt, timingSafeEqual } from 'node:crypto';

export interface Sealed {
  iv: Buffer;
  tag: Buffer;
  ct: Buffer;
}

export class Crypto {
  private readonly encKey: Buffer;
  private readonly hmacKey: Buffer;

  constructor(masterKeyB64: string) {
    const master = decodeKey(masterKeyB64);
    this.encKey = Buffer.from(hkdfSync('sha256', master, Buffer.alloc(0), 'wa-auth-v1', 32));
    this.hmacKey = Buffer.from(hkdfSync('sha256', master, Buffer.alloc(0), 'recipient-hmac-v1', 32));
  }

  /** AES-256-GCM with a fresh 96-bit IV. `aad` binds the ciphertext to its storage slot. */
  seal(plaintext: Buffer, aad: string): Sealed {
    const iv = randomBytes(12);
    const cipher = createCipheriv('aes-256-gcm', this.encKey, iv);
    cipher.setAAD(Buffer.from(aad, 'utf8'));
    const ct = Buffer.concat([cipher.update(plaintext), cipher.final()]);
    return { iv, tag: cipher.getAuthTag(), ct };
  }

  open(sealed: Sealed, aad: string): Buffer {
    const decipher = createDecipheriv('aes-256-gcm', this.encKey, sealed.iv);
    decipher.setAAD(Buffer.from(aad, 'utf8'));
    decipher.setAuthTag(sealed.tag);
    return Buffer.concat([decipher.update(sealed.ct), decipher.final()]);
  }

  /** Keyed hash of a phone number / name, so they are never stored in plaintext. */
  hmac(value: string): string {
    return createHmac('sha256', this.hmacKey).update(value, 'utf8').digest('hex');
  }
}

export function decodeKey(b64: string): Buffer {
  const s = b64.trim();
  const buf = /^[0-9a-fA-F]{64}$/.test(s) ? Buffer.from(s, 'hex') : Buffer.from(s, 'base64');
  if (buf.length !== 32) throw new Error('ENCRYPTION_KEY must decode to exactly 32 bytes (base64 or hex)');
  return buf;
}

export function sha256Hex(value: string): string {
  return createHash('sha256').update(value, 'utf8').digest('hex');
}

/** Constant-time string comparison (hashes both sides so lengths never leak). */
export function safeEqual(a: string, b: string): boolean {
  const ha = createHash('sha256').update(a, 'utf8').digest();
  const hb = createHash('sha256').update(b, 'utf8').digest();
  return timingSafeEqual(ha, hb) && a.length === b.length;
}

export function randomToken(bytes = 32): string {
  return randomBytes(bytes).toString('base64url');
}

const CODE_ALPHABET = 'ABCDEFGHJKMNPQRSTUVWXYZ23456789'; // 31 chars, no 0/O/1/I/L

export function randomCode(length = 10): string {
  let out = '';
  for (let i = 0; i < length; i++) out += CODE_ALPHABET[randomInt(CODE_ALPHABET.length)];
  return out;
}
