// Renders public/icons/icon.svg to the PNG sizes the manifest lists. Run once; the PNGs are committed.
import { chromium } from '@playwright/test';
import { readFileSync, writeFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const dir = resolve(dirname(fileURLToPath(import.meta.url)), '../public/icons');
const svg = readFileSync(resolve(dir, 'icon.svg'), 'utf8');
const browser = await chromium.launch();
const jobs = [
  ['icon-192.png', 192, false],
  ['icon-512.png', 512, false],
  ['icon-maskable-512.png', 512, true],
];
for (const [file, size, maskable] of jobs) {
  const page = await browser.newPage({ viewport: { width: size, height: size } });
  // Maskable icons need the art inside the central safe zone and a full-bleed background.
  const art = maskable
    ? `<div style="width:${size}px;height:${size}px;background:#0F6B47;display:grid;place-items:center"><div style="width:${size * 0.66}px">${svg}</div></div>`
    : `<div style="width:${size}px;height:${size}px">${svg}</div>`;
  await page.setContent(`<body style="margin:0;background:transparent">${art}<style>svg{width:100%;height:100%;display:block}</style></body>`);
  writeFileSync(resolve(dir, file), await page.screenshot({ omitBackground: true }));
  await page.close();
}
await browser.close();
