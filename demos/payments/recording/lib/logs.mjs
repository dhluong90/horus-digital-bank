// @ts-check
// Reads the log of a check script and gives the passed checks. Raw answers of the services never reach the picture.
import { existsSync, readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { raw, repo } from './env.mjs';

/** @param {string} log */
export function passed(log) {
  const lines = log.split('\n');
  if (lines.some((l) => /^\s*FAIL\b/.test(l) || /RESULT: FAIL/.test(l))) throw new Error('the log holds a failed check');
  return lines.filter((l) => /^\s*(PASS|OK):/.test(l)).map((l) => l.replace(/^\s*(PASS|OK):\s*/, ''));
}
/** @param {string} name */
export function realLog(name) {
  const at = resolve(raw, 'logs', `${name}.log`);
  if (!existsSync(at)) throw new Error(`no log ${name}: run-all.sh has not captured it`);
  const meta = JSON.parse(readFileSync(at.replace(/log$/, 'json'), 'utf8'));
  if (meta.exit !== 0) throw new Error(`${name} ended with exit code ${meta.exit}`);
  return { checks: passed(readFileSync(at, 'utf8')), build: meta.build };
}
const FILES = { 'step-up': 'tools/demo-step-up.sh', m0: 'tools/demo-m0.sh', m2: 'tools/demo-m2.sh', m3: 'tools/demo-m3.sh', m4: 'tools/demo-m4.sh', m5: 'tools/demo-m5.sh', m6: 'tools/demo-m6.sh', 'money-lock': 'tools/demo-money-lock.sh', scenes: 'tools/demo-payments.sh', 'config-change': 'tools/demo-payments.sh', 'at-22': 'demos/payments/recording/at-22.sh' };
/** For the draft only: the check labels as they stand in the script itself, so a renamed check is found before the recording. @param {string} name */
export function labels(name) {
  const src = readFileSync(resolve(repo, FILES[/** @type {keyof typeof FILES} */ (name)]), 'utf8');
  const found = [...src.matchAll(/\b(?:expect|expect_re|ok|check|pass)\s+"((?:[^"\\]|\\.)*)"/g)].map((m) => m[1] ?? '').concat([...src.matchAll(/OK: (.*)"$/gm)].map((m) => m[1] ?? ''));
  return found.map((l) => l.replace(/\\\$/g, 'S_DOLLAR').replace(/\$\{[^}]*\}|\$\([^)]*\)|\$\w+/g, '31').replace(/S_DOLLAR/g, '$'));
}
