// @ts-check
// Records UI scenes as frames with their captions. Usage:
//   node record.mjs --run R6 [--group lock] [--scene paynow]     on the real stack
//   node record.mjs --mock [--scene paynow]                          dry run on the mock servers of the channels
import { spawn } from 'node:child_process';
import { mkdirSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { parseArgs } from 'node:util';
import { room, saveBudget } from './lib/budget.mjs';
import { build, playwright, raw, repo, sleep, url } from './lib/env.mjs';
import { Stage } from './lib/stage.mjs';
import { scenes } from './plan.mjs';

const { values: o } = parseArgs({ options: { run: { type: 'string' }, group: { type: 'string' }, scene: { type: 'string', multiple: true }, mock: { type: 'boolean', default: false } } });
const mock = o.mock === true;
const picked = scenes.filter((s) => (o.scene ? o.scene.includes(s.id) : (!o.run || s.run === o.run) && (!o.group || s.group === o.group)));
if (picked.length === 0 || (!mock && !o.run && !o.scene)) { console.error('Nothing to record. Give --run R1 (to R11), --scene <id>, or --mock.'); process.exit(2); }

/** @type {import('node:child_process').ChildProcess[]} */
const servers = [];
const stopServers = () => { for (const p of servers) p.kill(); };
process.on('exit', stopServers);
/** @param {string} address */
const up = async (address) => { for (let i = 0; i < 80; i++) { if (await fetch(address).then(() => true, () => false)) return; await sleep(250); } throw new Error(`${address} did not start`); };
if (mock) {
  const side = (/** @type {string} */ dir, /** @type {string} */ api, /** @type {number} */ port) => {
    const cwd = resolve(process.env['MOCK_REPO'] ?? repo, 'channels', dir); // MOCK_REPO: another checkout, to try a scene on a change that is not merged
    servers.push(spawn(process.execPath, [api], { cwd, env: { ...process.env, MOCK_PORT: String(port) }, stdio: 'ignore' }));
    servers.push(spawn(process.execPath, ['node_modules/vite/bin/vite.js', 'preview', '--host', '127.0.0.1', '--strictPort', '--port', String(port + 1)], { cwd, env: { ...process.env, EDGE_URL: `http://127.0.0.1:${port}` }, stdio: 'ignore' }));
    return `http://127.0.0.1:${port + 1}`;
  };
  url.customer = side('customer-web', 'e2e/mock-edge.mjs', 18110);
  url.backOffice = side('back-office-web', 'e2e/mock-ops.mjs', 18210);
  await Promise.all([18110, 18111, 18210, 18211].map((p) => up(`http://127.0.0.1:${p}/`)));
}

const out = resolve(raw, mock ? 'mock' : 'real');
mkdirSync(out, { recursive: true });
const browser = await playwright().chromium.launch({ args: ['--force-color-profile=srgb', '--hide-scrollbars', ...(process.env['CHROME_ARGS'] ?? '--font-render-hinting=none').split(' ').filter(Boolean)] });
/** @type {Map<string, import('./lib/stage.mjs').Actor>} */
let actors = new Map();
let failed = 0;
for (const scene of picked) {
  if (mock) { actors = new Map(); await fetch('http://127.0.0.1:18110/__reset', { method: 'POST' }); }
  else await room(6);
  const stage = new Stage(browser, { mock, actors });
  const meta = { id: scene.id, ids: scene.ids, run: scene.run, source: mock ? 'mock' : 'real', build: build(), at: new Date().toISOString() };
  const dir = resolve(out, scene.id);
  for (const f of readdirSync(out)) if (f === scene.id || f.startsWith(`${scene.id}-failed`)) rmSync(resolve(out, f), { recursive: true });
  try {
    stage.troubleExpected = scene.id === 'try-again';
    await scene.play(stage);
    await stage.end();
    if (stage.refusedByEdge.length > 0 && scene.id !== 'try-again') throw new Error(`the edge refused ${stage.refusedByEdge.join(', ')}`);
    const seconds = stage.save(dir, meta);
    console.log(`ok   ${scene.id.padEnd(18)} ${seconds.toFixed(1)} s${scene.check ? `   check: ${scene.check}` : ''}`);
  } catch (e) {
    await stage.camera.off().catch(() => {});
    for (const [k, a] of stage.actors) await a.page.screenshot({ path: resolve(out, `${scene.id}-failed-${k}.png`) }).catch(() => {});
    const why = String(e instanceof Error ? e.message : e).split('\n').slice(0, 4).join(' ');
    if (!mock) await sleep(60_000); // a late answer tells a slow step from one that never ends
    writeFileSync(resolve(out, `${scene.id}-failed.txt`), why);
    console.log(`${scene.optional ? 'skip' : 'FAIL'} ${scene.id.padEnd(18)} ${why}`);
    for (const c of stage.answers) console.log(`call ${c.at}${c.times > 1 ? ` to ${c.to}, ${c.times} times,` : ''} ${c.line}`);
    if (!scene.optional) { failed += 1; if (!mock) break; }
  }
  if (mock) await stage.close();
  saveBudget();
}
await browser.close();
stopServers();
process.exit(failed === 0 ? 0 : 1);
