// @ts-check
// Cards, clips and captions to one MP4 (H.264, 40 MB or less) with one command. Usage:
//   node assemble.mjs             demos/payments/review.mp4, from the real recording only
//   node assemble.mjs --draft     raw/draft-mock.mp4, to judge the look; every caption says that it is a draft
//   node assemble.mjs --labels    only checks that every line of the check pages still exists in the scripts
import { execFileSync, spawn } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, renameSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { parseArgs } from 'node:util';
import { FPS, STRIP, VIEW, ffmpeg, kit, playwright, raw } from './lib/env.mjs';
import { labels, realLog } from './lib/logs.mjs';
import { Printer, cardPage, checksPage, stripPage, titlePage } from './lib/render.mjs';
import { readMs } from './lib/stage.mjs';
import { checks, scenes, video } from './plan.mjs';

const { values: o } = parseArgs({ options: { draft: { type: 'boolean', default: false }, labels: { type: 'boolean', default: false }, crf: { type: 'string', default: '22' }, card: { type: 'string', multiple: true } } });
const draft = o.draft === true;
const LIMIT = 40 * 1024 * 1024;
const H = VIEW.height + STRIP;

/** Lines of a check page, each proven by the log. @param {import('./plan.mjs').Checks} c */
function proof(c) {
  const { checks: found, build } = draft || o.labels ? { checks: labels(c.log), build: 'draft' } : realLog(c.log);
  for (const [want] of c.lines) if (!found.some((l) => want.test(l))) throw new Error(`${c.id}: no passed check for ${want}`);
  return { total: found.length, build };
}
if (o.labels) {
  let bad = 0;
  for (const c of checks) try { proof(c); } catch (e) { bad += 1; console.log(String(e)); }
  console.log(`${checks.length - bad} of ${checks.length} check pages match the scripts`);
  process.exit(bad === 0 ? 0 : 1);
}

const work = resolve(raw, draft ? 'work-draft' : 'work');
rmSync(work, { recursive: true, force: true });
mkdirSync(work, { recursive: true });

const cards = readFileSync(resolve(kit, '../cards.md'), 'utf8').split('\n').map((l) => l.match(/^\|\s*(\d+)\s*\|\s*(.+?)\s*\|\s*(.+?)\s*\|\s*(.+?)\s*\|$/)).filter((m) => m !== null)
  .map((m) => ({ n: Number(m[1]), title: m[2] ?? '', lines: (m[3] ?? '').split('<br>'), covers: m[4] ?? '' }));
/** Verdict lines, once the product review has given them: { "1": "Accepted", ... } @type {Record<string, string>} */
const verdicts = existsSync(resolve(kit, 'verdicts.json')) ? JSON.parse(readFileSync(resolve(kit, 'verdicts.json'), 'utf8')) : {};

const browser = await playwright().chromium.launch({ args: ['--font-render-hinting=none'] });
const printer = new Printer(browser);
const encode = ['-c:v', 'libx264', '-preset', 'slow', '-crf', String(o.crf), '-tune', 'animation', '-pix_fmt', 'yuv420p', '-r', String(FPS), '-g', String(FPS * 8), '-video_track_timescale', '12800', '-an'];

/** @param {string[]} args */
const run = (args) => execFileSync(ffmpeg, ['-hide_banner', '-v', 'error', '-y', ...args], { stdio: ['ignore', 'inherit', 'inherit'] });
/** One still picture, softly in and out. @param {string} name @param {string} html @param {number} seconds */
async function still(name, html, seconds) {
  const png = resolve(work, `${name}.png`);
  await printer.print(html, png, H);
  const mp4 = resolve(work, `${name}.mp4`);
  run(['-loop', '1', '-framerate', String(FPS), '-t', String(seconds), '-i', png, '-vf', `fade=in:st=0:d=0.3:color=white,fade=out:st=${seconds - 0.3}:d=0.3:color=white`, ...encode, mp4]);
  return { mp4, seconds };
}
/** @param {string} name @param {{ seconds: number, ids: string, captions: { t: number, who: string, text: string }[], frames: { t: number, path: string }[] }} clip */
async function moving(name, clip) {
  const strips = [];
  for (const [i, c] of clip.captions.entries()) {
    const png = resolve(work, `${name}-${i}.png`);
    await printer.print(stripPage({ who: c.who, text: c.text, ids: clip.ids, draft }), png, STRIP);
    strips.push({ png, from: i === 0 ? 0 : c.t, to: clip.captions[i + 1]?.t ?? 1e6 });
  }
  const chain = strips.map((s, i) => `[${i === 0 ? 'p' : `v${i}`}][${i + 1}:v]overlay=0:${VIEW.height}:enable='gte(t,${s.from.toFixed(3)})*lt(t,${s.to.toFixed(3)})'[v${i + 1}]`);
  const mp4 = resolve(work, `${name}.mp4`);
  const png = clip.frames[0]?.path.endsWith('.png');
  const p = spawn(ffmpeg, ['-hide_banner', '-v', 'error', '-y', '-f', 'image2pipe', '-c:v', png ? 'png' : 'mjpeg', '-framerate', String(FPS), '-i', 'pipe:0', ...strips.flatMap((s) => ['-i', s.png]),
    '-filter_complex', [`[0:v]scale=out_range=tv:out_color_matrix=bt709,format=yuv420p,pad=${VIEW.width}:${H}:0:0:white[p]`, ...chain].join(';'), '-map', `[v${strips.length}]`, ...encode, mp4], { stdio: ['pipe', 'inherit', 'inherit'] });
  const ended = new Promise((ok, no) => p.on('close', (rc) => (rc === 0 ? ok(undefined) : no(new Error(`ffmpeg ended with ${rc} on ${name}`)))));
  let at = 0;
  let shown = -1;
  let picture = Buffer.alloc(0);
  for (let i = 0; i < Math.ceil(clip.seconds * FPS); i++) {
    while (at + 1 < clip.frames.length && (clip.frames[at + 1]?.t ?? 0) <= i / FPS) at += 1;
    if (at !== shown) { picture = readFileSync(clip.frames[at]?.path ?? ''); shown = at; }
    if (!p.stdin.write(picture)) await new Promise((r) => p.stdin.once('drain', () => r(undefined)));
  }
  p.stdin.end();
  await ended;
  return { mp4, seconds: clip.seconds };
}
/** @param {import('./plan.mjs').Checks} c */
async function checkClip(c) {
  const { total } = proof(c);
  const lines = c.lines.map(([, text]) => ({ text }));
  const frames = [];
  let t = 0;
  for (let shown = 0; shown <= lines.length; shown++) {
    const path = resolve(work, `${c.id}-s${shown}.png`);
    await printer.print(checksPage({ title: c.title, command: c.command, lines, shown, checks: draft ? 'Draft: no script has run for this page.' : `Each line is a check that passed in this run. The script passed all of its ${total} checks.` }), path, VIEW.height);
    frames.push({ t, path });
    t += shown === 0 ? 0.9 : Math.max(0.9, (lines[shown - 1]?.text ?? '').split(' ').length * 0.15 + 0.2);
  }
  const seconds = Math.max(t + 1, readMs(c.caption) / 1000);
  return moving(c.id, { seconds, ids: c.ids, captions: [{ t: 0, who: 'Automatic checks on the running bank', text: c.caption }], frames });
}

/** @type {{ mp4: string, seconds: number }[]} */
const parts = [];
/** @type {string[]} */
const chapters = [];
/** @type {string[]} */
const missing = [];
const builds = new Set();
/** @type {Map<string, string[]>} what was recorded on which build */
const byBuild = new Map();
const from = (/** @type {string} */ b, /** @type {string} */ what) => { builds.add(b); byBuild.set(b, [...(byBuild.get(b) ?? []), what]); };
/** A trial file may leave out the check pages of one log (GAP_LOGS=m3). They show a named gap card; the final file has none. */
const gap = new Set((process.env['GAP_LOGS'] ?? '').split(',').filter(Boolean));
/** @type {string[]} */
const gaps = [];
let clock = 0;
const mmss = (/** @type {number} */ s) => `${String(Math.floor(s / 60)).padStart(2, '0')}:${String(Math.floor(s % 60)).padStart(2, '0')}`;
const add = (/** @type {{ mp4: string, seconds: number }} */ p) => { parts.push(p); clock += Math.ceil(p.seconds * FPS) / FPS; };

if (!o.card) add(await still('opening', titlePage('Payments acceptance run', ['26 cases, 20 capabilities.', 'Every scene was recorded on the running bank. Waits are cut.']), 3));
for (const card of cards) {
  if (o.card && !o.card.includes(String(card.n))) continue;
  chapters.push(`${mmss(clock)} ${card.n}. ${card.title} (${card.covers})`);
  add(await still(`card-${card.n}`, cardPage({ ...card, of: cards.length, verdict: verdicts[card.n] }), 3));
  for (const id of video[card.n] ?? []) {
    const page = checks.find((c) => c.id === id);
    if (page && gap.has(page.log)) { gaps.push(page.id); add(await still(`gap-${page.id}`, titlePage(`Gap in this trial file: ${page.title}`, [`The run that proves this page (${page.command}) is not part of this file.`, 'It is recorded last, on the final commit.']), 3)); continue; }
    if (page) { if (!draft) from(proof(page).build, id); add(await checkClip(page)); continue; }
    const scene = scenes.find((s) => s.id === id);
    const dir = resolve(raw, draft ? 'mock' : 'real', id);
    if (!existsSync(resolve(dir, 'meta.json'))) { missing.push(id); if (!draft && !scene?.optional) throw new Error(`the scene ${id} is not recorded`); continue; }
    const meta = JSON.parse(readFileSync(resolve(dir, 'meta.json'), 'utf8'));
    if (!draft && meta.source !== 'real') throw new Error(`${id} was recorded on mock servers and must not be in the video`);
    from(meta.build, id);
    add(await moving(id, { ...meta, frames: meta.frames.map((/** @type {{ t: number, file: string }} */ f) => ({ t: f.t, path: resolve(dir, f.file) })) }));
    process.stdout.write('.');
  }
}
if (!o.card) add(await still('closing', titlePage('Now it is your turn', ['Your verdict per case goes in REVIEW-PO.md.']), 3));
await browser.close();
if (!draft && builds.size > 1) {
  // Two commits are allowed only when same-product.sh proves that tools/demo-m3.sh is the one difference (run R10 recorded later).
  const pair = (process.env['TWO_COMMITS'] ?? '').split(/\s+/).filter(Boolean);
  if (pair.length !== 2) throw new Error(`the scenes come from different builds: ${[...builds].join(', ')}`);
  const said = execFileSync(resolve(kit, 'same-product.sh'), pair, { encoding: 'utf8' });
  const ids = pair.map((c) => execFileSync(resolve(kit, 'build-id.sh'), [c], { encoding: 'utf8' }).trim());
  if (builds.size !== 2 || [...builds].some((b) => !ids.includes(b))) throw new Error(`the builds ${[...builds].join(', ')} are not those of the two commits ${ids.join(', ')}`);
  const lines = ['Clips of this video come from two commits of the product. They differ only in tools/demo-m3.sh (checked by same-product.sh).', '', said.trimEnd(), ''];
  for (const [i, c] of pair.entries()) lines.push(`build ${ids[i]} (${c}): ${(byBuild.get(ids[i] ?? '') ?? []).join(', ')}`);
  writeFileSync(resolve(kit, 'evidence.txt'), `${lines.join('\n')}\n`);
}

writeFileSync(resolve(work, 'list.txt'), parts.map((p) => `file '${p.mp4}'`).join('\n'));
const target = draft ? resolve(raw, 'draft-mock.mp4') : resolve(kit, '../review.mp4');
const joined = resolve(work, 'joined.mp4');
run(['-f', 'concat', '-safe', '0', '-i', resolve(work, 'list.txt'), '-c', 'copy', '-movflags', '+faststart', joined]);
if (statSync(joined).size > LIMIT) { console.error(`The video is ${(statSync(joined).size / 1048576).toFixed(1)} MB. Run again with --crf 28, then --crf 34, or with FPS=15.`); process.exit(1); }
renameSync(joined, target);
writeFileSync(resolve(draft ? raw : kit, 'chapters.txt'), `${chapters.join('\n')}\n`);
console.log(`\n${target}\n${mmss(clock)} long, ${(statSync(target).size / 1048576).toFixed(1)} MB${missing.length ? `, without: ${missing.join(', ')}` : ''}${gaps.length ? `, gap cards: ${gaps.join(', ')}` : ''}`);
