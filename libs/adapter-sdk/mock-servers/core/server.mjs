// Mock bank core (D-033): zero dependencies, Node 22. Seeded from seed.json, state in memory.
// Skeleton surface: health, ping, account read, control reset. Postings arrive with the transfer feature.
import { createServer } from 'node:http';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';

const here = dirname(fileURLToPath(import.meta.url));
const loadSeed = () => JSON.parse(readFileSync(process.env.SEED_FILE ?? join(here, 'seed.json'), 'utf8'));

export function createCore() {
  let seed = loadSeed();
  let accounts = new Map(seed.accounts.map((a) => [a.id, { ...a }]));

  const json = (res, status, body) => {
    res.writeHead(status, { 'content-type': 'application/json' });
    res.end(JSON.stringify(body));
  };

  return createServer((req, res) => {
    const url = new URL(req.url, 'http://localhost');
    const path = url.pathname;
    if (req.method === 'GET' && path === '/health') return json(res, 200, { status: 'UP' });
    if (req.method === 'GET' && path === '/core/v1/ping') {
      return json(res, 200, { service: 'core-mock', downstream: [] });
    }
    if (req.method === 'GET' && path.startsWith('/core/v1/accounts/')) {
      const account = accounts.get(decodeURIComponent(path.split('/').pop()));
      if (!account) return json(res, 404, { code: 'CORE-404', title: 'Account not found' });
      return json(res, 200, { ...account, currency: seed.currency, businessDate: seed.businessDate });
    }
    if (req.method === 'POST' && path === '/control/reset') {
      seed = loadSeed();
      accounts = new Map(seed.accounts.map((a) => [a.id, { ...a }]));
      return json(res, 200, { reset: true, accounts: accounts.size });
    }
    return json(res, 404, { code: 'CORE-404', title: 'Not found' });
  });
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const port = Number(process.env.PORT ?? 9090);
  createCore().listen(port, () => console.log(JSON.stringify({ msg: 'core-mock listening', port })));
}
