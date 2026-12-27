import { afterAll, afterEach, beforeAll, describe, expect, it } from 'vitest';
import { cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import { Limits } from './Limits';
import type { CustomerLimit } from '../../api/types';

const sgd = (amountMinor: number) => ({ currency: 'SGD', amountMinor });
const paynow = (over: Partial<CustomerLimit> = {}): CustomerLimit => ({ limitType: 'SG_P2P', currency: 'SGD', bankMaximum: sgd(500000), limit: sgd(200000), used: sgd(25000), ...over });

let current: CustomerLimit = paynow();
let more: CustomerLimit[] = [];
const sets: Array<{ limit: { amountMinor: number }; stepUpToken?: string }> = [];
const server = setupServer(
  http.get('*/v1/payments/limits', () => HttpResponse.json({ limits: [current, ...more] })),
  http.post('*/v1/payments/limits/:type\\:set', async ({ request }) => {
    const b = (await request.json()) as { limit: { amountMinor: number }; stepUpToken?: string };
    sets.push(b);
    if (b.limit.amountMinor > 500000) return HttpResponse.json({ status: 422, code: 'LIMIT_ABOVE_BANK_MAXIMUM', title: 'Too much', detail: 'That is more than the bank allows. Nothing was changed. Choose a lower limit.' }, { status: 422 });
    if (b.limit.amountMinor > 200000 && !b.stepUpToken) return HttpResponse.json({ status: 422, code: 'STEP_UP_REQUIRED', title: 'Step-up required' }, { status: 422 });
    return HttpResponse.json(b.limit.amountMinor > 200000 ? paynow({ pendingLimit: b.limit as never, pendingEffectiveAt: '2026-12-16T12:42:00Z' }) : paynow({ limit: b.limit as never }));
  }),
);
beforeAll(() => server.listen({ onUnhandledFrame: 'error' }));
afterAll(() => server.close());
afterEach(() => {
  cleanup();
  current = paynow();
  more = [];
  sets.length = 0;
});

const renderIt = () => render(<QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}><Limits onExit={() => undefined} /></QueryClientProvider>);
const key = (d: string) => userEvent.click(screen.getByRole('button', { name: d }));

describe('Limits screens', () => {
  it('names a limit of a type the bank added by configuration with the bank\'s name (#682)', async () => {
    current = paynow({ limitType: 'SG_FAMILY_ALLOWANCE', displayName: 'Family allowance' });
    renderIt();
    expect(await screen.findByRole('button', { name: /Family allowance/ })).toHaveTextContent('S$2,000.00');
  });

  it('lists each limit with what is used, and a waiting raise, as the server gives them', async () => {
    current = paynow({ pendingLimit: sgd(300000), pendingEffectiveAt: '2026-12-16T12:42:00Z' });
    renderIt();
    const row = await screen.findByRole('button', { name: /PayNow/ });
    expect(row).toHaveTextContent('S$2,000.00');
    expect(row).toHaveTextContent('S$250.00 used today');
    expect(row).toHaveTextContent(/Goes up to S\$3,000\.00.* on 16 Dec, 8:42 pm/);
    // No doubled currency symbol anywhere on the screen.
    expect(document.body.textContent).not.toMatch(/\$\s*\$/);
  });

  it('names the family allowance row for what it is, never "Daily limit"', async () => {
    more = [{ limitType: 'SG_FAMILY_ALLOWANCE', displayName: 'Family allowance', currency: 'SGD', bankMaximum: sgd(200000), used: sgd(0) }];
    renderIt();
    const row = await screen.findByRole('button', { name: /Family allowance/ });
    expect(row).toHaveTextContent('S$2,000.00');
    expect(screen.queryByText('Daily limit')).toBeNull();
  });

  it('says the customer has set none, and that the banks own limits still apply, when no figure is known', async () => {
    more = [{ limitType: 'SG_FAMILY_ALLOWANCE', displayName: 'Family allowance', currency: 'SGD', used: sgd(0) }];
    renderIt();
    const row = await screen.findByRole('button', { name: /Family allowance/ });
    expect(row).toHaveTextContent('Not set by you');
    expect(row).toHaveTextContent("The bank's own limits still apply.");
    // A row that has a figure does not say it.
    expect(await screen.findByRole('button', { name: /PayNow/ })).not.toHaveTextContent('Not set by you');
  });

  it('a lower limit is saved without a step-up and starts now', async () => {
    renderIt();
    await userEvent.click(await screen.findByRole('button', { name: /PayNow/ }));
    expect(screen.getByRole('button', { name: 'Save limit' })).toBeDisabled();
    for (const d of '150') await key(d);
    await userEvent.click(screen.getByRole('button', { name: 'Save limit' }));
    expect(await screen.findByText('Your new limit is set')).toBeVisible();
    expect(sets).toEqual([{ limit: sgd(15000) }]);
  });

  it('a higher limit asks "Confirm it\'s you" because the server says so', async () => {
    renderIt();
    await userEvent.click(await screen.findByRole('button', { name: /PayNow/ }));
    for (const d of '3000') await key(d);
    await userEvent.click(screen.getByRole('button', { name: 'Save limit' }));
    server.use(http.post('*/v1/payments/step-ups', () => HttpResponse.json({ challengeId: 'sup_1', action: 'CUSTOMER_LIMIT_RAISE', method: 'SMS_OTP', status: 'PENDING', expiresAt: '2099-01-01T00:00:00Z', attemptsRemaining: 3 }, { status: 201 })));
    expect(await screen.findByRole('heading', { name: 'Confirm it’s you' })).toBeVisible();
  });

  it('shows the bank wording above the maximum and keeps Save off until the number changes', async () => {
    renderIt();
    await userEvent.click(await screen.findByRole('button', { name: /PayNow/ }));
    for (const d of '9999') await key(d);
    await userEvent.click(screen.getByRole('button', { name: 'Save limit' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Choose S$5,000.00 or less.');
    expect(document.body.textContent).not.toMatch(/\$\s*\$/);
    expect(screen.getByRole('button', { name: 'Save limit' })).toBeDisabled();
    await key('0');
    expect(screen.getByRole('button', { name: 'Save limit' })).toBeEnabled();
  });

  it('too many tries: says when to try again, never the raw answer, and holds Save until then', async () => {
    server.use(
      http.post('*/v1/payments/limits/:type\\:set', () => HttpResponse.json({ status: 429, code: 'RATE_LIMITED', title: 'Too many requests', detail: 'Retry after 1 seconds' }, { status: 429, headers: { 'Retry-After': '1' } }), { once: true }),
    );
    renderIt();
    await userEvent.click(await screen.findByRole('button', { name: /PayNow/ }));
    for (const d of '150') await key(d);
    await userEvent.click(screen.getByRole('button', { name: 'Save limit' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Too many tries. This try did not go through. Wait 1 second, then try again.');
    expect(screen.queryByText(/Retry after/)).toBeNull();
    const save = screen.getByRole('button', { name: 'Save limit' });
    expect(save).toBeDisabled();
    await waitFor(() => expect(save).toBeEnabled(), { timeout: 3000 });
    await userEvent.click(save);
    expect(await screen.findByText('Your new limit is set')).toBeVisible();
    expect(sets).toEqual([{ limit: sgd(15000) }]);
  });

  it('never shows a limit type code, and tolerates a type it has no word for', async () => {
    current = paynow({ limitType: 'SG_NEW_THING' });
    renderIt();
    expect(await screen.findByRole('button', { name: /Daily limit/ })).toBeVisible();
    expect(screen.queryByText(/SG_/)).toBeNull();
  });
});
