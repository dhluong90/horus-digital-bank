import { expect, type Page } from '@playwright/test';

export const MOCK = `http://127.0.0.1:${process.env['MOCK_PORT'] ?? '8199'}`;
export type Who = 'aisha' | 'daniel' | 'mei';
export const NAME: Record<Who, string> = { aisha: 'Aisha Tan', daniel: 'Daniel Koh', mei: 'Mei Ong' };
export const ROLE: Record<Who, string> = { aisha: 'Maker', daniel: 'Checker', mei: 'Viewer' };

export async function reset(): Promise<void> {
  await fetch(`${MOCK}/__reset`);
}

/** The real sign-in: the app redirects to the Keycloak stand-in, the person is picked there, and the code is exchanged with PKCE. */
export async function signInAs(page: Page, who: Who, path = '/'): Promise<void> {
  await page.context().clearCookies();
  await page.goto(path);
  await page.getByTestId('signin').click();
  await page.locator(`a[data-user="${who}"]`).click();
  await expect(page.getByTestId('who-name')).toHaveText(NAME[who]);
  await expect(page.getByTestId('who-role')).toHaveText(ROLE[who]);
  if (path !== '/') {
    await page.goto(path);
    await expect(page.getByTestId('who-name')).toHaveText(NAME[who]);
  }
}

const b64 = (o: object) => Buffer.from(JSON.stringify(o)).toString('base64url');

/** A second checker decides through the API while someone has the request open, so the person on the screen comes too late. */
export async function otherCheckerDecides(path: string, reason?: string): Promise<void> {
  const claims = { sub: 'usr_omar.lee', name: 'Omar Lee', scope: 'payments:operator', realm_access: { roles: ['payments-operator', 'payments-ops-checker'] } };
  const res = await fetch(`${MOCK}/api/v1/${path}`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${b64({ alg: 'none' })}.${b64(claims)}.x`, 'Idempotency-Key': `omar-${path}`, 'If-Match': '"1"', 'Content-Type': 'application/json' },
    ...(reason ? { body: JSON.stringify({ reason }) } : {}),
  });
  expect(res.status).toBe(200);
}

/** A request another maker sends through the API. Answers its id. */
export async function otherMakerAsksForSwitch(paymentType: string, reason: string): Promise<string> {
  const claims = { sub: 'usr_rina.lau', name: 'Rina Lau', scope: 'payments:operator', realm_access: { roles: ['payments-operator', 'payments-ops-maker'] } };
  const res = await fetch(`${MOCK}/api/v1/kill-switch-changes`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${b64({ alg: 'none' })}.${b64(claims)}.x`, 'Idempotency-Key': `rina-${paymentType}`, 'Content-Type': 'application/json' },
    body: JSON.stringify({ paymentType, killSwitch: true, reason }),
  });
  expect(res.status).toBe(201);
  return ((await res.json()) as { changeId: string }).changeId;
}

export async function signOut(page: Page): Promise<void> {
  await page.getByRole('button', { name: 'Sign out' }).click();
  await expect(page.getByTestId('signin')).toBeVisible();
}
