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

export async function signOut(page: Page): Promise<void> {
  await page.getByRole('button', { name: 'Sign out' }).click();
  await expect(page.getByTestId('signin')).toBeVisible();
}
