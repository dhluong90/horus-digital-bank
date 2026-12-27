import { expect, test, type BrowserContext, type Page } from '@playwright/test';
import { MOCK, reset, signInAs, signOut } from './support';

// Full Chromium with the back/forward cache on, as a person's browser has it (project `bfcache`).
test.beforeEach(reset);

const subjectOf = (auth: string | undefined): string | null => {
  const part = auth?.split('.')[1];
  return part ? (JSON.parse(Buffer.from(part, 'base64url').toString()) as { sub: string }).sub : null;
};

/** The operator behind every call to the API that a tab makes. */
function watch(page: Page): string[] {
  const subjects: string[] = [];
  page.on('request', (r) => {
    if (r.url().includes('/api/v1/')) subjects.push(subjectOf(r.headers()['authorization']) ?? 'none');
  });
  return subjects;
}

const signedOutScreen = (page: Page) => expect(page.getByTestId('signin')).toBeVisible();
const noOperatorData = async (page: Page) => {
  await expect(page.getByTestId('who-name')).toHaveCount(0);
  await expect(page.getByTestId('block-row')).toHaveCount(0);
};

/** A second tab for the same person: it signs in on its own, as every tab does. */
async function twoTabs(context: BrowserContext): Promise<Page> {
  const other = await context.newPage();
  await other.goto('/blocks');
  await other.getByTestId('signin').click();
  // Keycloak knows the person already: no chooser comes.
  await expect(other.getByTestId('who-name')).toBeVisible();
  return other;
}

test('Back after sign-out brings back nothing of the former operator, and the other operator is the only one', async ({ page, context }) => {
  const calls = watch(page);
  await page.addInitScript(() => addEventListener('pageshow', (e) => { if (e.persisted) window.name = 'from-cache'; }));
  await signInAs(page, 'aisha', '/blocks');
  await expect(page.getByTestId('block-row')).toHaveCount(3);
  await signOut(page);
  calls.length = 0;
  await page.goBack({ waitUntil: 'commit' });
  // The page came from the cache, or was loaded again: either way it shows the sign-in page and holds no token.
  await signedOutScreen(page);
  await noOperatorData(page);
  expect(await page.evaluate(() => window.name)).toBe('from-cache');
  // Someone else signs in, in another tab: the first tab never acts as the former operator.
  const other = await context.newPage();
  const otherCalls = watch(other);
  await signInAs(other, 'daniel', '/blocks');
  await expect(other.getByTestId('who-name')).toHaveText('Daniel Koh');
  await page.bringToFront();
  await page.waitForTimeout(500);
  await noOperatorData(page);
  expect(calls).toEqual([]);
  expect(new Set(otherCalls)).toEqual(new Set(['usr_daniel.koh']));
});

test('sign-out leaves the page empty before it can be kept, and sends the id token to Keycloak', async ({ page }) => {
  const logout: string[] = [];
  page.on('request', (r) => r.url().includes('/protocol/openid-connect/logout') && logout.push(r.url()));
  await signInAs(page, 'aisha', '/blocks');
  await signOut(page);
  expect(logout).toHaveLength(1);
  expect(new URL(logout[0] as string).searchParams.get('id_token_hint')).toBe('idtoken-aisha');
  expect(await page.evaluate(() => Object.keys(sessionStorage))).toEqual([]);
});

test('a 401 ends the session at once: sign-in page, no data, no more calls, no silent sign-in on reload', async ({ page }) => {
  await signInAs(page, 'aisha', '/blocks');
  await expect(page.getByTestId('block-row')).toHaveCount(3);
  await page.route('**/api/v1/**', (r) => r.fulfill({ status: 401, contentType: 'application/problem+json', body: '{"status":401}' }));
  await page.getByRole('link', { name: 'Approvals' }).click();
  await expect(page.getByTestId('signin-message')).toHaveText('Your session ended. Sign in again.');
  await noOperatorData(page);
  await page.unroute('**/api/v1/**');
  const calls = watch(page);
  await page.reload();
  await signedOutScreen(page);
  await noOperatorData(page);
  expect(calls).toEqual([]);
});

test('the token end time ends the session on screen without a call', async ({ page }) => {
  await page.clock.install();
  const calls = watch(page);
  await signInAs(page, 'aisha', '/blocks');
  await expect(page.getByTestId('block-row')).toHaveCount(3);
  calls.length = 0;
  await page.clock.fastForward('01:01:00');
  await expect(page.getByTestId('signin-message')).toHaveText('Your session ended. Sign in again.');
  await noOperatorData(page);
  expect(calls).toEqual([]);
});

test('other tabs follow: a sign-out ends them', async ({ page, context }) => {
  await signInAs(page, 'aisha', '/blocks');
  const second = await twoTabs(context);
  await signOut(page);
  await expect(second.getByTestId('signin-message')).toHaveText('You signed out in another tab, or someone else signed in there. Sign in again.');
  await noOperatorData(second);
});

test('other tabs follow: another person signing in ends the tab of the former operator', async ({ page, context }) => {
  const calls = watch(page);
  await signInAs(page, 'aisha', '/blocks');
  await expect(page.getByTestId('block-row')).toHaveCount(3);
  calls.length = 0;
  const other = await context.newPage();
  await signInAs(other, 'daniel', '/blocks');
  await expect(page.getByTestId('signin-message')).toBeVisible();
  await noOperatorData(page);
  expect(calls).toEqual([]);
});

test('the same person signing in again in a new tab leaves the open tab alone', async ({ page, context }) => {
  await signInAs(page, 'aisha', '/blocks');
  await twoTabs(context);
  await page.waitForTimeout(500);
  await expect(page.getByTestId('who-name')).toHaveText('Aisha Tan');
});

test.afterAll(async () => {
  await fetch(`${MOCK}/__reset`);
});
