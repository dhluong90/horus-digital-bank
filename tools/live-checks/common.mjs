import { mkdirSync } from 'node:fs';
import { createRequire } from 'node:module';
export const { chromium, expect } = createRequire(new URL('../../channels/customer-web/package.json', import.meta.url))('@playwright/test');
export const edge = 'http://localhost:8080';
const shots = process.env.SHOTS_DIR ?? 'shots';
mkdirSync(shots, { recursive: true });
const t0 = Date.now();
export const log = (...a) => console.log(((Date.now() - t0) / 1000).toFixed(1) + 's', ...a);
export async function open(init) {
  const browser = await chromium.launch();
  const page = await (await browser.newContext({ viewport: { width: 390, height: 844 } })).newPage();
  if (init) await page.addInitScript(init);
  page.on('response', (r) => { if (r.status() >= 400) log('http', r.status(), r.request().method(), new URL(r.url()).pathname); });
  return { browser, page };
}
/** A failure here is marked, so the run can tell a sign-in that did not answer (exit 4) from a failed check (exit 1). */
export async function signIn(page, user = 'satish', password = process.env.DEMO_USER_PASSWORD ?? 'Satish-demo-1') {
  try { await enter(page, user, password); } catch (e) { e.signIn = true; throw e; }
}
async function enter(page, user, password) {
  await page.goto(edge + '/?hour=12');
  await page.getByLabel('Username').fill(user);
  await page.getByLabel('Password').fill(password);
  await page.getByRole('button', { name: 'Log in' }).click();
  await page.getByRole('navigation', { name: 'Main' }).waitFor();
  log('signed in');
}
export async function fail(page, name, e) {
  log(`${name}: FAIL`, e.message.split('\n')[0]);
  log('screen:', JSON.stringify((await page.locator('body').innerText().catch(() => '')).slice(0, 700)));
  await page.screenshot({ path: `${shots}/${name}-fail.png` }).catch(() => {});
}
/** One picture of the present page per screen size, then back to the phone size. */
export async function snap(page, name) {
  for (const [w, h] of [[390, 844], [1440, 900], [1440, 1200]]) {
    await page.setViewportSize({ width: w, height: h });
    await page.waitForTimeout(300);
    await page.screenshot({ path: `${shots}/${w}x${h}-${name}.png` });
  }
  await page.setViewportSize({ width: 390, height: 844 });
}
