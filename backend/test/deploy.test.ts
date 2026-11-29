import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { loadConfig, testConfig } from '../src/config.js';

const deployFile = (name: string) => readFileSync(fileURLToPath(new URL(`../deploy/${name}`, import.meta.url)), 'utf8');

function parseEnv(text: string): Record<string, string> {
  const env: Record<string, string> = {};
  for (const line of text.split(/\r?\n/)) {
    const m = /^([A-Z0-9_]+)=(.*)$/.exec(line.trim());
    if (m) env[m[1]!] = m[2]!;
  }
  return env;
}

describe('deploy/.env.production.example', () => {
  const env = parseEnv(deployFile('.env.production.example'));

  it('lists every configuration variable', () => {
    const missing = Object.keys(testConfig()).filter((k) => !(k in env));
    expect(missing).toEqual([]);
  });

  it('ships with no secret values', () => {
    for (const k of ['ENCRYPTION_KEY', 'ADMIN_TOKEN', 'FAMILY_PEPPER', 'FAMILY_NTFY_TOKEN', 'TELEGRAM_BOT_TOKEN', 'WA_CLOUD_TOKEN', 'PLAY_SERVICE_ACCOUNT_JSON', 'RTDN_SHARED_SECRET', 'WA_CLOUD_APP_SECRET']) {
      expect(env[k], k).toBe('');
    }
  });

  it('loads as a valid production config once the secrets are filled in', () => {
    const cfg = loadConfig({
      ...env,
      ENCRYPTION_KEY: Buffer.alloc(32, 3).toString('base64'),
      FAMILY_PEPPER: Buffer.alloc(32, 4).toString('base64'),
      ADMIN_TOKEN: 'x'.repeat(64),
    });
    expect(cfg).toMatchObject({
      NODE_ENV: 'production',
      PUBLIC_BASE_URL: 'https://ur-api.z88.tech',
      TRUST_PROXY: true,
      HOST: '0.0.0.0',
      ADMIN_HOST: '127.0.0.1',
      FEATURE_FAMILY_V2: true,
      FAMILY_NTFY_SERVER: 'https://ur-ntfy.z88.tech',
      FAMILY_NTFY_PUBLISH_URL: 'http://172.30.77.11:8080',
      OTP_SENDERS: 'pool',
      OTP_DEV_LOG: false,
      FREE_PROMO_TIER: 'basic',
      PLAY_ALLOW_TEST_PURCHASES: false,
      TELEGRAM_MODE: 'off',
    });
    expect(cfg.FREE_PROMO_UNTIL).toBeUndefined();
  });

  it('keeps the pool abuse limits tight while the launch promo gives every install Basic', () => {
    const n = (k: string) => Number(env[k]);
    expect(env.FREE_PROMO_TIER).toBe('basic'); // never pro with the shared pool
    expect(n('DEVICE_LIMIT_PER_DAY')).toBeLessThanOrEqual(20);
    expect(n('DEVICE_MAX_RECIPIENTS_PER_DAY')).toBeLessThanOrEqual(5);
    expect(n('RECIPIENT_LIMIT_PER_HOUR')).toBeLessThanOrEqual(2);
    expect(n('DEVICE_REGISTRATIONS_PER_IP_PER_HOUR')).toBeLessThanOrEqual(5);
    expect(n('POOL_LIMIT_PER_DAY')).toBeLessThanOrEqual(150);
    // Codes share the pool's daily budget and must not starve alerts.
    expect(n('OTP_POOL_PER_DAY')).toBeLessThanOrEqual(n('POOL_LIMIT_PER_DAY') / 2);
  });

  it('cannot be flipped to log OTP codes', () => {
    expect(() => loadConfig({ ...env, ENCRYPTION_KEY: Buffer.alloc(32, 3).toString('base64'), OTP_DEV_LOG: 'true' })).toThrow(/OTP_DEV_LOG/);
  });
});

describe('deploy/Caddyfile.snippet', () => {
  const caddy = deployFile('Caddyfile.snippet');
  it('blocks /admin on the API site and proxies only the public port', () => {
    expect(caddy).toMatch(/@admin path \/admin \/admin\/\*\s+respond @admin 404/);
    expect(caddy).toContain('reverse_proxy urgentring-api:8080');
    expect(caddy).not.toMatch(/reverse_proxy[^\n]*:8081/);
  });
  it('proxies ntfy on its unprivileged port and closes old streams on reload', () => {
    expect(caddy).toContain('reverse_proxy urgentring-ntfy:8080');
    expect(caddy).toMatch(/stream_close_delay \S+/);
  });
});

describe('deploy/docker-compose.yml + ntfy-server.yml', () => {
  const compose = deployFile('docker-compose.yml');
  const ntfy = deployFile('ntfy-server.yml');
  it('uses the hand-made external network so `down` never removes what the hisaab Caddy needs', () => {
    expect(compose).toMatch(/external: true\s+name: urgentring_edge/);
    expect(compose).not.toMatch(/^\s*ipam:/m);
  });
  it('hardens both containers and runs ntfy unprivileged on 8080', () => {
    expect(compose).toMatch(/no-new-privileges:true/);
    expect(compose).toMatch(/cap_drop: \[ALL\]/);
    expect(compose).toMatch(/read_only: true/);
    expect(compose.match(/<<: \*hardening/g)).toHaveLength(2);
    expect(compose).toContain('user: "1000:1000"');
    // Shared host: nothing is published; Caddy reaches the containers over hisaab-rakho_internal.
    expect(compose).not.toMatch(/^\s*ports:/m);
    expect(compose).toContain('name: hisaab-rakho_internal');
    expect(compose).toContain('http://localhost:8080/v1/health');
    expect(ntfy).toMatch(/^listen-http: ":8080"\r?$/m);
  });
});
