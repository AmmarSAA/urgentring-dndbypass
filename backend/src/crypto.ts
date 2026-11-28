import {
  createCipheriv,
  createDecipheriv,
  createHash,
  createHmac,
  createPublicKey,
  diffieHellman,
  generateKeyPairSync,
  hkdfSync,
  randomBytes,
  randomInt,
  timingSafeEqual,
} from 'node:crypto';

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

/**
 * Family v2 subkeys (FAMILY_V2.md section 3). Kept apart from the recipient-hmac key, so the
 * number directory cannot be joined with send_log without the master key.
 */
export class FamilyKeys {
  private readonly directoryKey: Buffer;
  private readonly otpKey: Buffer;
  private readonly topicKey: Buffer;

  constructor(masterKeyB64: string, pepperB64?: string) {
    const master = decodeKey(masterKeyB64);
    const derive = (info: string) => Buffer.from(hkdfSync('sha256', master, Buffer.alloc(0), info, 32));
    this.directoryKey = pepperB64 ? Buffer.from(pepperB64, 'base64') : derive('family-directory-v1');
    this.otpKey = derive('family-otp-v1');
    this.topicKey = derive('family-topic-v1');
  }

  /** HMAC of an E.164 number; the only form of a number the directory stores. */
  numberHmac(e164: string): string {
    return createHmac('sha256', this.directoryKey).update(e164, 'utf8').digest('hex');
  }

  otpHmac(verificationId: string, code: string): string {
    return createHmac('sha256', this.otpKey).update(`${verificationId}:${code}`, 'utf8').digest('hex');
  }

  sealTopic(topic: string, deviceId: string): Sealed {
    const iv = randomBytes(12);
    const cipher = createCipheriv('aes-256-gcm', this.topicKey, iv);
    cipher.setAAD(Buffer.from(`family-topic\0${deviceId}`, 'utf8'));
    const ct = Buffer.concat([cipher.update(topic, 'utf8'), cipher.final()]);
    return { iv, tag: cipher.getAuthTag(), ct };
  }

  openTopic(sealed: Sealed, deviceId: string): string {
    const decipher = createDecipheriv('aes-256-gcm', this.topicKey, sealed.iv);
    decipher.setAAD(Buffer.from(`family-topic\0${deviceId}`, 'utf8'));
    decipher.setAuthTag(sealed.tag);
    return Buffer.concat([decipher.update(sealed.ct), decipher.final()]).toString('utf8');
  }
}

/** keyId = base64url(SHA-256("urgentring/family/keyid/v2" || pub)[0..16]), 22 characters. */
export function keyIdOf(pub: Buffer): string {
  return createHash('sha256').update('urgentring/family/keyid/v2', 'utf8').update(pub).digest().subarray(0, 16).toString('base64url');
}

/** Small-order X25519 u-coordinates (after clearing bit 255), from the libsodium blocklist. */
const SMALL_ORDER = [
  '0000000000000000000000000000000000000000000000000000000000000000',
  '0100000000000000000000000000000000000000000000000000000000000000',
  'e0eb7a7c3b41b8ae1656e3faf19fc46ada098deb9c32b1fd866205165f49b800',
  '5f9c95bca3508c24b1d0b1559c83ef5b04445cc4581c8e86d8224eddd09f1157',
  'ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f',
  'edffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f',
  'eeffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f',
];

/** True for a 32-byte X25519 public key that is not all zero or a known small-order point. */
export function isValidX25519Public(pub: Buffer): boolean {
  if (pub.length !== 32) return false;
  const masked = Buffer.from(pub);
  masked[31] = masked[31]! & 0x7f;
  if (SMALL_ORDER.includes(masked.toString('hex'))) return false;
  // Belt and braces: a key whose shared secret with a random key is all zero is unusable.
  try {
    const priv = generateKeyPairSync('x25519').privateKey;
    const peer = createPublicKey({ key: { kty: 'OKP', crv: 'X25519', x: pub.toString('base64url') }, format: 'jwk' });
    const shared = diffieHellman({ privateKey: priv, publicKey: peer });
    return !shared.every((b) => b === 0);
  } catch {
    return false;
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
