import { expect, test, type BrowserContext, type Page } from '@playwright/test';
import { MOCK, reset, signInAs, signOut } from './support';
import { shoot } from './shots';

// Full Chromium with the back/forward cache on, as a person's browser has it (project `bfcache`).
test.beforeEach(reset);

// Keycloak's own link on its re-authentication page is called "Restart login" (checked on the real realm).
const HINT = 'If the password page shows another name, choose Restart login.';
const hint = (page: Page) => page.getByTestId('signin-hint');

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
  await other.locator('a[data-user="aisha"]').click();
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
  await expect(page.getByTestId('signin-message')).toHaveText('Your session has ended. Sign in again.');
  await expect(hint(page)).toHaveText(HINT);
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
  await expect(page.getByTestId('signin-message')).toHaveText('Your session has ended. Sign in again.');
  await noOperatorData(page);
  expect(calls).toEqual([]);
});

test('other tabs follow: a sign-out ends them', async ({ page, context }) => {
  await signInAs(page, 'aisha', '/blocks');
  const second = await twoTabs(context);
  await signOut(page);
  await expect(second.getByTestId('signin-message')).toHaveText('You signed out in another tab. Sign in again.');
  await expect(hint(second)).toHaveCount(0);
  await shoot(second, 'session-signed-out-in-another-tab');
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

test('after a failed sign-out, the Sign in button leads to the password page, never back to the former operator', async ({ page }) => {
  await signInAs(page, 'daniel', '/blocks');
  await page.route('**/protocol/openid-connect/logout*', (r) => r.abort());
  await page.getByRole('button', { name: 'Sign out' }).click().catch(() => undefined);
  await page.waitForTimeout(500);
  // Keycloak was not reached: its session for the checker is still open. The next person opens the back office.
  await page.unroute('**/protocol/openid-connect/logout*');
  await page.goto('/');
  await page.getByTestId('signin').click();
  await expect(page.locator('a[data-user]').first()).toBeVisible();
  await expect(page.getByTestId('who-name')).toHaveCount(0);
});

test('after a 401, the Sign in button leads to the password page, never back to the former operator', async ({ page }) => {
  await signInAs(page, 'aisha', '/blocks');
  await page.route('**/api/v1/**', (r) => r.fulfill({ status: 401, contentType: 'application/problem+json', body: '{"status":401}' }));
  await page.getByRole('link', { name: 'Approvals' }).click();
  await expect(page.getByTestId('signin-message')).toBeVisible();
  await page.unroute('**/api/v1/**');
  await page.getByTestId('signin').click();
  await expect(page.locator('a[data-user]').first()).toBeVisible();
  await expect(page.getByTestId('who-name')).toHaveCount(0);
});

test('a plain reload of a running session signs the same person in again without a password', async ({ page }) => {
  await signInAs(page, 'aisha', '/blocks');
  await page.reload();
  await expect(page.getByTestId('who-name')).toHaveText('Aisha Tan');
});

test('Keycloak refusing a quiet sign-in ends on the sign-in page with a message, after one try', async ({ page }) => {
  await signInAs(page, 'aisha', '/blocks');
  let tries = 0;
  await page.route('**/protocol/openid-connect/auth*', (r) => {
    tries += 1;
    const u = new URL(r.request().url());
    return r.fulfill({ status: 302, headers: { Location: `${u.searchParams.get('redirect_uri')}?error=temporarily_unavailable&state=${u.searchParams.get('state')}` } });
  });
  await page.reload();
  await expect(page.getByTestId('signin-message')).toHaveText('We could not sign you in. Try again. If it happens again, contact IT support.');
  await page.waitForTimeout(1000);
  expect(tries).toBe(1);
  await signedOutScreen(page);
});

test('a computer whose clock is hours ahead still signs in and keeps its session', async ({ page }) => {
  await page.clock.setFixedTime(Date.now() + 2 * 3_600_000);
  await signInAs(page, 'aisha', '/blocks');
  await page.waitForTimeout(1000);
  await expect(page.getByTestId('who-name')).toHaveText('Aisha Tan');
  await expect(page.getByTestId('signin-message')).toHaveCount(0);
});

test('text typed and not sent is asked about before the page is closed', async ({ page }) => {
  const dialogs: string[] = [];
  page.on('dialog', (d) => {
    dialogs.push(d.type());
    void d.dismiss();
  });
  await signInAs(page, 'aisha', '/blocks');
  await page.getByLabel('Customer number').click();
  await page.keyboard.type('C-2093');
  await page.close({ runBeforeUnload: true });
  await expect.poll(() => dialogs).toEqual(['beforeunload']);
});

test('an empty form is not asked about', async ({ page }) => {
  const dialogs: string[] = [];
  page.on('dialog', (d) => {
    dialogs.push(d.type());
    void d.dismiss();
  });
  await signInAs(page, 'aisha', '/blocks');
  await page.close({ runBeforeUnload: true });
  await expect.poll(() => page.isClosed()).toBe(true);
  expect(dialogs).toEqual([]);
});

test('signing out with text typed does not ask, and nothing of it stays on the page', async ({ page }) => {
  const dialogs: string[] = [];
  page.on('dialog', (d) => {
    dialogs.push(d.type());
    void d.dismiss();
  });
  await signInAs(page, 'aisha', '/blocks');
  await page.getByLabel('Customer number').click();
  await page.keyboard.type('C-2093');
  await signOut(page);
  expect(dialogs).toEqual([]);
});

test('text from the address never reaches the sign-in page', async ({ page }) => {
  await page.goto('/?error=access_denied&error_description=Call%20999%20now%20to%20unlock&state=x');
  await expect(page.getByTestId('signin-message')).toHaveText('We could not sign you in. Try again. If it happens again, contact IT support.');
  await expect(page.locator('body')).not.toContainText('999');
  await shoot(page, 'session-sign-in-failed');
  await expect(page).toHaveURL(/\/$/);
});

const TYPED = 'Your session has ended. Text you had not sent is lost. Sign in again.';

test('the end of the token says that typed text is lost only when text was typed', async ({ page }) => {
  await page.clock.install();
  await signInAs(page, 'aisha', '/blocks');
  await page.getByLabel('Customer number').click();
  await page.keyboard.type('C-2093');
  await page.clock.fastForward('01:01:00');
  await expect(page.getByTestId('signin-message')).toHaveText(TYPED);
  await expect(hint(page)).toHaveText(HINT);
  await shoot(page, 'session-ended-typed');
  await expect(page.locator('body')).not.toContainText('C-2093');
});

test('a session that ends while a request is on its way says to sign in and check that it arrived', async ({ page }) => {
  await page.clock.install();
  await signInAs(page, 'aisha', '/blocks');
  await page.route('**/payment-blocks/customers/*:block', () => new Promise(() => undefined));
  await page.getByLabel('Customer number').fill('C-2093');
  await page.getByLabel('Customer number').press('Enter');
  await expect(page.getByTestId('found')).toBeVisible();
  await page.getByLabel('Reason', { exact: true }).fill('Customer called.');
  await page.getByTestId('block-now').click();
  await page.clock.fastForward('01:01:00');
  await expect(page.getByTestId('signin-message')).toHaveText('Your session ended while a request was being sent. Sign in and check whether it arrived before you send it again.');
  await expect(hint(page)).toHaveText(HINT);
  await shoot(page, 'session-ended-request-on-its-way');
});

test('another person signing in names what happened, and typed text is said to be lost', async ({ page, context }) => {
  await signInAs(page, 'aisha', '/blocks');
  await page.getByLabel('Customer number').click();
  await page.keyboard.type('C-2093');
  const other = await context.newPage();
  await signInAs(other, 'daniel', '/blocks');
  await expect(page.getByTestId('signin-message')).toHaveText('Someone else signed in on this browser, so this tab was signed out. Text you had not sent is lost. Sign in again.');
  await expect(hint(page)).toHaveText(HINT);
  await shoot(page, 'session-other-person-signed-in');
});

test('a sign-out that did not work says so, shows no data and never looks like a sign-out', async ({ page }) => {
  await signInAs(page, 'daniel', '/blocks');
  await page.route('**/protocol/openid-connect/logout*', (r) => r.abort());
  await page.getByRole('button', { name: 'Sign out' }).click().catch(() => undefined);
  await page.waitForTimeout(500);
  await page.unroute('**/protocol/openid-connect/logout*');
  await page.goto('/');
  await expect(page.getByTestId('signin-message')).toHaveText('We could not finish signing you out. Close all browser windows before you leave this computer.');
  await expect(hint(page)).toHaveText(HINT);
  await shoot(page, 'session-signout-did-not-work');
  await expect(page.locator('body')).not.toContainText(/You are signed out|signed out successfully/i);
  await noOperatorData(page);
});

test('a first sign-in page has no hint', async ({ page }) => {
  await page.goto('/');
  await expect(page.getByTestId('signin')).toBeVisible();
  await expect(hint(page)).toHaveCount(0);
});

test('a sign-out that worked shows no message', async ({ page }) => {
  await signInAs(page, 'aisha', '/blocks');
  await signOut(page);
  await expect(page.getByTestId('signin-message')).toHaveCount(0);
  await expect(hint(page)).toHaveCount(0);
  await expect(page).toHaveURL(/\/$/);
});

test('a computer that slept: only Date moved on, and the session still ends when the page shows again', async ({ page }) => {
  await signInAs(page, 'aisha', '/blocks');
  await expect(page.getByTestId('block-row')).toHaveCount(3);
  await page.clock.setFixedTime(Date.now() + 2 * 3_600_000);
  await page.evaluate(() => window.dispatchEvent(new Event('focus')));
  await expect(page.getByTestId('signin-message')).toHaveText('Your session has ended. Sign in again.');
  await shoot(page, 'session-ended');
  await noOperatorData(page);
});

test('a sign-in after a sign-out that stalled works at the first try', async ({ page }) => {
  await signInAs(page, 'aisha', '/blocks');
  // The sign-out address answers "no content": the browser stays on the page and the sign-out is never finished.
  await page.route('**/protocol/openid-connect/logout*', (r) => r.fulfill({ status: 204 }));
  await page.getByRole('button', { name: 'Sign out' }).click();
  await expect(page.getByTestId('signin')).toBeVisible();
  await page.getByTestId('signin').click();
  await page.locator('a[data-user="daniel"]').click();
  await expect(page.getByTestId('who-name')).toHaveText('Daniel Koh');
});

test('a computer that slept: the page empties by itself, without a focus event or the timer', async ({ page }) => {
  await signInAs(page, 'aisha', '/blocks');
  await expect(page.getByTestId('block-row')).toHaveCount(3);
  await page.clock.setFixedTime(Date.now() + 2 * 3_600_000);
  await expect(page.getByTestId('signin-message')).toHaveText('Your session has ended. Sign in again.', { timeout: 15_000 });
  await noOperatorData(page);
});

test.afterAll(async () => {
  await fetch(`${MOCK}/__reset`);
});
