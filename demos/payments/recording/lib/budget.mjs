// @ts-check
// The edge takes 10 commands (POST) and 60 reads (GET) a minute from one address. The kit counts what its own pages send, keeps the
// count between runs, and waits off camera before a scene that would go over. It also reads the pace file of the demo scripts.
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { tmpdir, userInfo } from 'node:os';
import { join, resolve } from 'node:path';
import { raw, sleep } from './env.mjs';

const file = resolve(raw, 'budget.json');
const WINDOW = 62_000;
/** @type {{ posts: number[], gets: number[] }} */
let seen = { posts: [], gets: [] };
if (existsSync(file)) seen = JSON.parse(readFileSync(file, 'utf8'));

const recent = (/** @type {number[]} */ list) => list.filter((t) => Date.now() - t < WINDOW);
export const saveBudget = () => { mkdirSync(raw, { recursive: true }); seen = { posts: recent(seen.posts), gets: recent(seen.gets) }; writeFileSync(file, JSON.stringify(seen)); };
/** @param {string} method */
export const count = (method) => { (method === 'POST' ? seen.posts : seen.gets).push(Date.now()); };

function scriptsWait() {
  const pace = join(process.env['TMPDIR'] ?? tmpdir(), `horus-demo-pace-${userInfo().uid}`);
  if (!existsSync(pace)) return 0;
  const [start, n] = readFileSync(pace, 'utf8').trim().split(' ').map(Number);
  return n && start ? Math.max(0, start * 1000 + WINDOW - Date.now()) : 0;
}
/** Waits until `posts` more commands and `gets` more reads fit in the minute. @param {number} posts @param {number} gets */
export async function room(posts, gets = 30) {
  for (;;) {
    const p = recent(seen.posts);
    const g = recent(seen.gets);
    const over = (/** @type {number[]} */ list, /** @type {number} */ more, /** @type {number} */ max) => list.length > 0 && list.length + more > max;
    const wait = Math.max(scriptsWait(), over(p, posts, 9) ? (p[0] ?? 0) + WINDOW - Date.now() : 0, over(g, gets, 56) ? (g[0] ?? 0) + WINDOW - Date.now() : 0);
    if (wait <= 0) return;
    console.log(`   waiting ${Math.ceil(wait / 1000)} s for the edge limit (off camera)`);
    await sleep(wait + 250);
  }
}
