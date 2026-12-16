// Generates typed API paths from the BFF contracts (experience/*/api/openapi.yaml).
// The generated files in src/api/generated are committed so the build does not need the contracts.
import { existsSync, mkdirSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const root = resolve(here, '..');
const jobs = [
  ['customer-bff', resolve(root, '../../experience/customer-bff/api/openapi.yaml')],
  ['payments-bff', resolve(root, '../../experience/payments-bff/api/openapi.yaml')],
];
// Direct debits (#313, #314): until PR #509 is merged, the routes are generated from that branch's contract.
// GIRO_CONTRACT=/path/to/openapi.yaml npm run gen:api
if (process.env.GIRO_CONTRACT) jobs.push(['payments-bff-giro', resolve(process.env.GIRO_CONTRACT)]);
mkdirSync(resolve(root, 'src/api/generated'), { recursive: true });
for (const [name, real] of jobs) {
  if (!existsSync(real)) throw new Error(`contract not found: ${real}`);
  const src = real;
  const out = resolve(root, `src/api/generated/${name}.d.ts`);
  console.log(`${name}: ${src.replace(root, '.')}`);
  execFileSync('npx', ['openapi-typescript', src, '-o', out], { cwd: root, stdio: 'inherit' });
}
