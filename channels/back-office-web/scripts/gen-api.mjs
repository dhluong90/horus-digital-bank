// Generates typed API paths from the contracts the back office calls (D-141: payments directly).
// The generated files in src/api/generated are committed so the build does not need the contracts.
import { existsSync, mkdirSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const jobs = [
  ['payments', resolve(root, '../../services/payments/api/openapi.yaml')],
];
mkdirSync(resolve(root, 'src/api/generated'), { recursive: true });
for (const [name, src] of jobs) {
  if (!existsSync(src)) throw new Error(`contract not found: ${src}`);
  execFileSync('npx', ['openapi-typescript', src, '-o', resolve(root, `src/api/generated/${name}.d.ts`)], { cwd: root, stdio: 'inherit' });
}
