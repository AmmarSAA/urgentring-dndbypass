/* eslint-disable no-console */
/**
 * Operator CLI. Talks to the running server's loopback admin API.
 *
 *   npm run pool -- add +447700900123     link a shared number (prints pairing code)
 *   npm run pool -- list                  list pool numbers + health
 *   npm run pool -- status [+4477...]     health of all numbers, or status of one
 *   npm run pool -- remove +447700900123  log out + wipe a number
 *   npm run admin -- grant <deviceId> <basic|pro> <days>   test entitlement without Play
 */
const base = `http://127.0.0.1:${process.env.ADMIN_PORT ?? '8081'}`;
const token = process.env.ADMIN_TOKEN;

async function call(method: string, path: string, body?: unknown): Promise<{ status: number; data: any }> {
  const res = await fetch(base + path, {
    method,
    headers: { Authorization: `Bearer ${token}`, ...(body ? { 'Content-Type': 'application/json' } : {}) },
    ...(body ? { body: JSON.stringify(body) } : {}),
  });
  const text = await res.text();
  let data: any = text;
  try {
    data = JSON.parse(text);
  } catch {
    /* plain */
  }
  return { status: res.status, data };
}

function printHealth(numbers: any[]): void {
  if (!numbers.length) return console.log('No pool numbers. Add one with: npm run pool -- add +<E.164>');
  console.table(
    numbers.map((n) => ({
      phone: n.phone,
      status: n.status,
      connectedSince: n.connectedSince ?? '-',
      'sent/failed': `${n.sentTotal}/${n.failedTotal}`,
      'min/hour/day': `${n.window.minute}/${n.window.hour}/${n.window.day}`,
      disconnects: n.disconnects,
      lastError: n.lastError ?? '-',
    })),
  );
}

async function main(): Promise<void> {
  if (!token) throw new Error('ADMIN_TOKEN must be set in the environment (same value as the server)');
  const [cmd, ...args] = process.argv.slice(2);
  switch (cmd) {
    case 'add': {
      const phone = args[0];
      if (!phone || !/^\+[1-9]\d{6,14}$/.test(phone)) throw new Error('usage: pool add +<E.164 number>');
      const r = await call('POST', '/admin/pool', { phone });
      if (r.status !== 200) throw new Error(`server: ${JSON.stringify(r.data)}`);
      console.log(`\nPairing code for ${phone}:  ${r.data.pairingCode}\n`);
      console.log('On that phone: WhatsApp > Settings > Linked devices > Link a device >');
      console.log('"Link with phone number instead" and enter the code above.');
      console.log(`Waiting up to ${r.data.expiresInSec}s for the link to complete...`);
      const deadline = Date.now() + r.data.expiresInSec * 1000;
      while (Date.now() < deadline) {
        await new Promise((res) => setTimeout(res, 3000));
        const s = await call('GET', `/admin/pool/${encodeURIComponent(phone)}`);
        const st = s.data?.status;
        if (st === 'open') return console.log('Linked. The number is now in rotation.');
        if (st === 'logged_out' || st === 'banned' || st === 'expired') throw new Error(`pairing ended with status: ${st}`);
      }
      throw new Error('pairing timed out');
    }
    case 'list':
    case 'status': {
      if (args[0]) {
        const r = await call('GET', `/admin/pool/${encodeURIComponent(args[0])}`);
        return console.log(JSON.stringify(r.data, null, 2));
      }
      const r = await call('GET', '/admin/pool');
      if (r.status !== 200) throw new Error(`server: ${JSON.stringify(r.data)}`);
      printHealth(r.data.numbers);
      return console.log(`queue length: ${r.data.queueLength}`);
    }
    case 'remove': {
      const phone = args[0];
      if (!phone) throw new Error('usage: pool remove +<E.164 number>');
      const r = await call('DELETE', `/admin/pool/${encodeURIComponent(phone)}`);
      return console.log(r.data?.removed ? 'Removed (logged out and wiped).' : 'Not found.');
    }
    case 'grant': {
      const [deviceId, tier, days] = args;
      const r = await call('POST', '/admin/grant', { deviceId, tier, days: Number(days) });
      return console.log(JSON.stringify(r.data, null, 2));
    }
    default:
      console.log('usage: npm run pool -- add <E.164> | list | status [E.164] | remove <E.164>');
      console.log('       npm run admin -- grant <deviceId> <basic|pro> <days>');
      process.exitCode = cmd ? 1 : 0;
  }
}

main().catch((err) => {
  const msg = (err as Error).message;
  console.error(/ECONNREFUSED|fetch failed/.test(msg) ? `Cannot reach the admin API at ${base}. Is the server running with ADMIN_TOKEN set?` : msg);
  process.exit(1);
});
