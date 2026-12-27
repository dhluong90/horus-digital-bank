// @ts-check
// Paths and addresses of the recording kit. Playwright comes from the customer channel, so the kit has no packages of its own.
import { createRequire } from 'node:module';
import { execFileSync, spawn } from 'node:child_process';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

export const kit = resolve(dirname(fileURLToPath(import.meta.url)), '..');
export const repo = resolve(kit, '../../..');
export const raw = resolve(kit, 'raw');
export const ffmpeg = process.env['FFMPEG'] ?? 'ffmpeg';

/** The app is recorded at 1440x900, untouched. The caption sits on its own strip below, so it never covers the product. */
export const VIEW = { width: 1440, height: 900 };
export const STRIP = 100;
export const FPS = Number(process.env['FPS'] ?? 25);

const need = createRequire(resolve(repo, 'channels/customer-web/package.json'));
/** @returns {typeof import('playwright-core')} */
export const playwright = () => {
  try {
    return need('playwright-core');
  } catch {
    throw new Error('Playwright is missing. Run: npm ci --prefix channels/customer-web');
  }
};

export const url = {
  customer: process.env['CUSTOMER_URL'] ?? 'http://localhost:8080',
  backOffice: process.env['BACK_OFFICE_URL'] ?? 'http://localhost:8083',
};

export const build = () => execFileSync(resolve(kit, 'build-id.sh'), { encoding: 'utf8' }).trim();
/** @param {number} ms */
export const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
/** Runs a step of the kit that has no picture. @param {string} script @param {string[]} args @returns {Promise<void>} */
export const runStep = (script, ...args) => new Promise((ok, no) => {
  const p = spawn(resolve(kit, script), args, { cwd: repo, stdio: 'inherit' });
  p.on('error', no);
  p.on('exit', (code) => (code === 0 ? ok() : no(new Error(`${script} ended with ${code}`))));
});
/** Runs a check script during a scene and keeps its log for the check pages, as run-all.sh does. @param {string} log @param {string} script @returns {Promise<void>} */
export const runScript = (log, script) => new Promise((ok, no) => {
  const p = spawn(resolve(kit, 'capture.sh'), [log, script], { cwd: repo, stdio: 'inherit' });
  p.on('error', no);
  p.on('exit', (code) => (code === 0 ? ok() : no(new Error(`${script} ended with ${code}`))));
});
