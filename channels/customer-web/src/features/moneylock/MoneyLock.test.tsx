import { afterAll, afterEach, beforeAll, describe, expect, it } from 'vitest';
import { cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import { MoneyLock } from './MoneyLock';
import { HarbourRefusal } from '../refusal/HarbourRefusal';
import { bffWording } from '../../api/moneyLockApi';
import { ApiError } from '../../api/client';
import type { Account, MoneyLock as Lock } from '../../api/types';

const sgd = (amountMinor: number) => ({ currency: 'SGD', amountMinor });
const accounts: Account[] = [{ accountId: '100-200001-1', name: 'Everyday', maskedNumber: '0001', balance: sgd(500000), availableBalance: sgd(500000) }];
const LCK = 'lck_aaaaaaaaaaaaaaaaaaaaaaaa';
const lock = (over: Partial<Lock> = {}): Lock => ({ lockId: LCK, accountId: '100-200001-1', amount: sgd(300000), status: 'LOCKED', lockedAt: '2026-12-12T09:00:00Z', balance: sgd(500000), availableBalance: sgd(200000), ...over });

let locks: Lock[] = [];
let pages: Lock[][] | null = null;
let waitHours = 48;
const calls: string[] = [];
const server = setupServer(
  http.get('*/v1/payments/money-locks', ({ request }) => {
    const cursor = new URL(request.url).searchParams.get('cursor');
    if (pages) {
      const i = cursor ? Number(cursor) : 0;
      return HttpResponse.json({ locks: pages[i], ...(i + 1 < pages.length ? { nextCursor: String(i + 1) } : {}) });
    }
    return HttpResponse.json({ locks });
  }),
  http.get('*/v1/payments/money-locks/availability', () => HttpResponse.json({ accountId: '100-200001-1', balance: sgd(500000), availableBalance: sgd(locks[0] ? 200000 : 500000) })),
  http.get('*/v1/payments/money-locks/policy', () => HttpResponse.json({ unlockWaitHours: waitHours })),
  http.get('*/v1/payments/money-locks/:id', ({ params }) => HttpResponse.json({ lockId: params['id'], accountId: '100-200001-1', amount: sgd(300000), status: 'RELEASED', lockedAt: '2026-12-12T09:00:00Z' })),
  http.post('*/v1/payments/money-locks/:id', ({ params }) => {
    calls.push(String(params['id']));
    return HttpResponse.json(lock({ status: 'LOCKED' }));
  }),
);
beforeAll(() => server.listen({ onUnhandledFrame: 'error' }));
afterAll(() => server.close());
afterEach(() => {
  cleanup();
  pages = null;
  waitHours = 48;
  server.resetHandlers();
  calls.length = 0;
});

const renderIt = (ui: React.ReactElement) => render(<QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>{ui}</QueryClientProvider>);

describe('Money Lock screens', () => {
  it('with no lock, shows the intro and no figure it was not given', async () => {
    locks = [];
    renderIt(<MoneyLock accounts={accounts} onExit={() => undefined} />);
    expect(await screen.findByRole('heading', { name: 'Keep some money out of reach' })).toBeVisible();
    expect(screen.getByText('Locked money cannot be sent or paid.')).toBeVisible();
    expect(await screen.findByText('Unlocking needs an extra check and takes 48 hours.')).toBeVisible();
  });

  it('says the unlock wait the BFF gives, in the singular too', async () => {
    locks = [lock()];
    waitHours = 1;
    renderIt(<MoneyLock accounts={accounts} onExit={() => undefined} />);
    expect(await screen.findByText('Unlocking takes 1 hour.')).toBeVisible();
  });

  it('reads every page of the lock list', async () => {
    pages = [[lock({ lockId: 'lck_bbbbbbbbbbbbbbbbbbbbbbbb' })], [lock()]];
    renderIt(<MoneyLock accounts={accounts} onExit={() => undefined} />);
    expect(await screen.findByText('Money Lock is on')).toBeVisible();
    expect(pages).toHaveLength(2);
  });

  it('on the amount screen, shows Available from the availability read when there is no lock', async () => {
    locks = [];
    renderIt(<MoneyLock accounts={accounts} onExit={() => undefined} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Lock money' }));
    expect(await screen.findByText('S$5,000.00 available in Everyday')).toBeVisible();
  });

  it('writes the currency sign once on the Lock button', async () => {
    locks = [];
    renderIt(<MoneyLock accounts={accounts} onExit={() => undefined} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Lock money' }));
    for (const d of '3000') await userEvent.click(screen.getByRole('button', { name: new RegExp(`^${d}$`) }));
    const button = screen.getByRole('button', { name: 'Lock S$3,000.00' });
    expect(button.textContent).not.toMatch(/\$\s*\$/);
    expect(button.textContent?.match(/\$/g)).toHaveLength(2); // once for the screen reader text, once for the visual text
  });

  it('after the wait, reads the lock as released and shows the account figures', async () => {
    locks = [lock({ status: 'UNLOCKING', unlockAt: '2026-12-14T12:42:00Z' })];
    const view = renderIt(<MoneyLock accounts={accounts} onExit={() => undefined} />);
    expect(await screen.findByText(/It unlocks on/)).toBeVisible();
    locks = [];
    // The list is read again when the app comes back to the foreground.
    window.dispatchEvent(new Event('visibilitychange'));
    document.dispatchEvent(new Event('visibilitychange'));
    expect(await screen.findByRole('heading', { name: 'Your money is available again' })).toBeVisible();
    expect(await screen.findByText('The lock has ended.')).toBeVisible();
    expect(await screen.findAllByText('S$5,000.00', { selector: 'dd' })).toHaveLength(2); // balance and Available, both from the availability read
    view.unmount();
  });

  it('shows the locked and available amounts exactly as the server sent them', async () => {
    locks = [lock()];
    renderIt(<MoneyLock accounts={accounts} onExit={() => undefined} />);
    expect(await screen.findByText('S$3,000.00 is locked.')).toBeVisible();
    expect(screen.getByText('S$2,000.00')).toBeVisible();
    expect(screen.getByText('S$5,000.00')).toBeVisible();
  });

  it('while unlocking, shows the unlock time in Singapore time and keeping it locked asks for no step-up', async () => {
    locks = [lock({ status: 'UNLOCKING', unlockAt: '2026-12-14T12:42:00Z' })];
    renderIt(<MoneyLock accounts={accounts} onExit={() => undefined} />);
    expect(await screen.findByText('It unlocks on 14 Dec, 8:42 pm. Until then it stays locked.')).toBeVisible();
    await userEvent.click(screen.getByRole('button', { name: 'Keep it locked' }));
    await waitFor(() => expect(calls).toEqual([`${LCK}:cancel-unlock`]));
    expect(screen.queryByRole('heading', { name: 'Confirm it’s you' })).toBeNull();
  });

  it('Unlock money opens the step-up sheet and cancelling it calls nothing', async () => {
    locks = [lock()];
    server.use(http.post('*/v1/payments/step-ups', () => HttpResponse.json({ challengeId: 'sup_1', action: 'MONEY_LOCK_UNLOCK', method: 'SMS_OTP', status: 'PENDING', expiresAt: new Date(Date.now() + 300_000).toISOString(), attemptsRemaining: 3 }, { status: 201 })));
    renderIt(<MoneyLock accounts={accounts} onExit={() => undefined} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Unlock money' }));
    expect(await screen.findByRole('heading', { name: 'Confirm it’s you' })).toBeVisible();
    await userEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(await screen.findByRole('heading', { name: 'Money Lock is on' })).toBeVisible();
    expect(calls).toEqual([]);
  });

  it('a refusal on lock shows the BFF sentence as given', async () => {
    locks = [];
    const wording = 'That is more than you have available. Nothing was locked. Choose a smaller amount.';
    server.use(http.post('*/v1/payments/money-locks', () => HttpResponse.json({ status: 422, code: 'MONEY_LOCK_AMOUNT_EXCEEDS_AVAILABLE', title: 'x', detail: wording }, { status: 422 })));
    renderIt(<MoneyLock accounts={accounts} onExit={() => undefined} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Lock money' }));
    for (const d of '9000') await userEvent.click(screen.getByRole('button', { name: new RegExp(`^${d}$`) }));
    await userEvent.click(screen.getByRole('button', { name: 'Lock S$9,000.00' }));
    expect(await screen.findByRole('alert')).toHaveTextContent(wording);
  });
});

describe('locked-money refusal (screen 36)', () => {
  it('shows our sentence, the lock figures and Available from the availability read', async () => {
    locks = [lock()];
    server.use(http.get('*/v1/home', () => HttpResponse.json({ displayName: 'Satish', accounts })));
    renderIt(
      <HarbourRefusal
        route="account"
        rejection={{ code: 'FUNDS_LOCKED', message: 'This payment needs money you have locked. No money moved.', limit: null }}
        amount={null}
        toName="Mei"
        onChange={() => undefined}
        onExit={() => undefined}
        onOpenMoneyLock={() => undefined}
      />,
    );
    expect(screen.getByText('Locked money cannot be sent.')).toBeVisible();
    expect(screen.queryByText('This payment needs money you have locked. No money moved.')).toBeNull();
    expect(await screen.findByText('S$3,000.00')).toBeVisible();
    expect(await screen.findByText('S$2,000.00')).toBeVisible();
    expect(screen.getByRole('button', { name: 'Open Money Lock' })).toBeVisible();
  });
});

describe('bffWording', () => {
  it('returns the detail only when there is one', () => {
    expect(bffWording(new ApiError({ status: 409, detail: 'Money Lock is already on for this account.' }))).toBe('Money Lock is already on for this account.');
    expect(bffWording(new ApiError({ status: 422, title: 'Money Lock was not changed', detail: '  ' }))).toBe('Money Lock was not changed');
    expect(bffWording(new ApiError({ status: 503 }))).toBeNull();
    expect(bffWording(new Error('offline'))).toBeNull();
  });
});
