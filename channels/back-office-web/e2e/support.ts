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
const RINA = { sub: 'usr_rina.lau', name: 'Rina Lau', scope: 'payments:operator svc:payments.ops.read svc:payments.ops.make', realm_access: { roles: ['payments-operator', 'payments-ops-maker'] } };
const OMAR = { sub: 'usr_omar.lee', name: 'Omar Lee', scope: 'payments:operator svc:payments.ops.read svc:payments.ops.check', realm_access: { roles: ['payments-operator', 'payments-ops-checker'] } };

/** A call another operator makes through the API while someone has the screen open. */
async function as(who: typeof RINA, path: string, body: object = {}): Promise<Record<string, string>> {
  const res = await fetch(`${MOCK}/api/v1/${path}`, {
    method: 'POST',
    headers: {
      Authorization: `Bearer ${b64({ alg: 'none' })}.${b64(who)}.x`,
      'Idempotency-Key': crypto.randomUUID(),
      ...(path.startsWith('repair-cases/') ? {} : { 'If-Match': '"1"' }),
      'Content-Type': 'application/json',
    },
    body: JSON.stringify(body),
  });
  expect(res.ok, path).toBe(true);
  return (await res.json()) as Record<string, string>;
}

/** A second checker decides first, so the person on the screen comes too late. */
export async function otherCheckerDecides(path: string, reason?: string): Promise<void> {
  await as(OMAR, path, reason ? { reason } : {});
}

/** A request another maker sends. Answers its id. */
export async function otherMakerAsksForSwitch(paymentType: string, reason: string): Promise<string> {
  return (await as(RINA, 'kill-switch-changes', { paymentType, killSwitch: true, reason }))['changeId'] ?? '';
}

/** Another maker prepares a repair, so it waits for a checker. */
export async function otherMakerPreparesRepair(caseId: string, note = 'The hub settled it'): Promise<void> {
  await as(RINA, `repair-cases/${caseId}:claim`);
  const check = await as(RINA, `repair-cases/${caseId}:check-hub`);
  await as(RINA, `repair-cases/${caseId}:prepare`, { action: 'RESOLVE_SETTLED', note, hubCheckId: check['checkId'] });
}

export async function signOut(page: Page): Promise<void> {
  await page.getByRole('button', { name: 'Sign out' }).click();
  await expect(page.getByTestId('signin')).toBeVisible();
}
