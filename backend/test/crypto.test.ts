import { describe, expect, it } from 'vitest';
import { Crypto, decodeKey, randomCode, safeEqual } from '../src/crypto.js';
import { openDb } from '../src/db.js';
import { EncryptedAuthStore } from '../src/whatsapp/authState.js';

const KEY = Buffer.alloc(32, 9).toString('base64');

describe('crypto', () => {
  const c = new Crypto(KEY);

  it('round-trips AES-256-GCM with unique IVs', () => {
    const a = c.seal(Buffer.from('secret'), 'slot');
    const b = c.seal(Buffer.from('secret'), 'slot');
    expect(a.iv.equals(b.iv)).toBe(false);
    expect(a.iv.length).toBe(12);
    expect(a.tag.length).toBe(16);
    expect(c.open(a, 'slot').toString()).toBe('secret');
  });

  it('rejects wrong AAD, tampered ciphertext and wrong key', () => {
    const s = c.seal(Buffer.from('secret'), 'slot');
    expect(() => c.open(s, 'other')).toThrow();
    const t = { ...s, ct: Buffer.from(s.ct) };
    t.ct[0]! ^= 1;
    expect(() => c.open(t, 'slot')).toThrow();
    expect(() => new Crypto(Buffer.alloc(32, 1).toString('base64')).open(s, 'slot')).toThrow();
  });

  it('validates key length and accepts hex', () => {
    expect(() => decodeKey('c2hvcnQ=')).toThrow(/32 bytes/);
    expect(decodeKey('ab'.repeat(32)).length).toBe(32);
  });

  it('hmac is stable and key-dependent', () => {
    expect(c.hmac('x')).toBe(c.hmac('x'));
    expect(new Crypto(Buffer.alloc(32, 2).toString('base64')).hmac('x')).not.toBe(c.hmac('x'));
  });

  it('safeEqual and codes', () => {
    expect(safeEqual('abc', 'abc')).toBe(true);
    expect(safeEqual('abc', 'abd')).toBe(false);
    expect(safeEqual('abc', 'abcd')).toBe(false);
    const code = randomCode(10);
    expect(code).toMatch(/^[A-HJ-KM-NP-Z2-9]{10}$/);
  });
});

describe('EncryptedAuthStore', () => {
  it('stores Baileys creds and keys encrypted and restores them', async () => {
    const db = openDb(':memory:');
    const store = new EncryptedAuthStore(db, new Crypto(KEY));
    const { state, saveCreds } = store.load('pool:+15550001111');
    expect(state.creds.registered).toBe(false);
    state.creds.registered = true;
    await saveCreds();
    await state.keys.set({ 'pre-key': { '1': { public: Buffer.from('pubkey-bytes'), private: Buffer.from('privkey-bytes') } } });

    const rows = db.prepare('SELECT ct FROM wa_auth').all() as { ct: Buffer }[];
    expect(rows.length).toBe(2);
    for (const r of rows) {
      expect(r.ct.includes(Buffer.from('privkey-bytes'))).toBe(false);
      expect(r.ct.toString('utf8')).not.toContain('registered');
    }

    const again = store.load('pool:+15550001111');
    expect(again.state.creds.registered).toBe(true);
    const keys = await again.state.keys.get('pre-key', ['1', '2']);
    expect(Buffer.from(keys['1']!.private).toString()).toBe('privkey-bytes');
    expect(keys['2']).toBeUndefined();

    await again.state.keys.set({ 'pre-key': { '1': null } });
    expect(await again.state.keys.get('pre-key', ['1'])).toEqual({});

    // Ciphertext moved to another session cannot be opened (AAD binding).
    db.prepare("UPDATE wa_auth SET session_key = 'pool:+15550002222' WHERE item_key = 'creds'").run();
    expect(() => store.load('pool:+15550002222')).toThrow();

    store.wipe('pool:+15550001111');
    expect(store.hasCreds('pool:+15550001111')).toBe(false);
  });
});
