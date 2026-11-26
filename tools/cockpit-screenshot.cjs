// Opens one payment-order instance in the engine cockpit and saves a 1440x900 screenshot.
//   NODE_PATH=channels/customer-web/node_modules node tools/cockpit-screenshot.cjs <instanceId> <out.png> [diagram|timeline]
// The operator password comes from HORUS_DEMO_PASSWORD (demo default ops-demo-1). Dev profile only.
const { chromium } = require('playwright');

const [instanceId, out, tab = 'diagram'] = process.argv.slice(2);
if (!instanceId || !out) {
  console.error('usage: cockpit-screenshot.cjs <instanceId> <out.png> [diagram|timeline]');
  process.exit(2);
}
const base = process.env.COCKPIT_URL ?? 'http://127.0.0.1:8081';

(async () => {
  const browser = await chromium.launch();
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  await page.goto(`${base}/login`);
  await page.fill('#username', 'ops');
  await page.fill('#password', process.env.HORUS_DEMO_PASSWORD ?? 'ops-demo-1');
  await page.click('button[type=submit]');
  await page.waitForURL(`${base}/`);
  await page.goto(`${base}/bpm/cockpit/#/instances/${instanceId}`);
  await page.getByRole('heading', { name: 'Payment order' }).waitFor();
  if (tab === 'timeline') {
    await page.getByRole('tab', { name: 'Timeline' }).click();
  }
  await page.waitForTimeout(1500);
  await page.screenshot({ path: out });
  console.log(`saved ${out} from ${base}/bpm/cockpit/#/instances/${instanceId}`);
  await browser.close();
})().catch((e) => {
  console.error(e);
  process.exit(1);
});
