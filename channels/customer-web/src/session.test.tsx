import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { delay, http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import { App } from './App';
import { FakeEventSource } from './test/fakeEventSource';

// Two customers one after the other on one device: the second never sees anything of the first, however the first session ended (#716).
const sgd = (amountMinor: number) => ({ currency: 'SGD', amountMinor });
const FIRST = /Satish|S\$1,234\.56|Kopi Corner|Rohan|S\$7,777\.00|S\$4,321\.00/;
let who: 'satish' | 'meiling' | null = null;
/** The second customer's reads never answer: whatever shows then can only be old. */
let hang = false;
/** Ends the first session with the next read. */
let over = false;

const problem = (status: number, code: string) => HttpResponse.json({ type: 'about:blank', title: code, status, code }, { status, headers: { 'Content-Type': 'application/problem+json' } });
const read = (path: string, answer: () => object) =>
  http.get(path, async () => {
    if (!who || over) return problem(401, 'UNAUTHENTICATED');
    if (hang) await delay('infinite');
    return HttpResponse.json(answer());
  });
const server = setupServer(
  read('*/v1/home', () => ({ displayName: 'Satish', accounts: [{ accountId: '100-1', name: 'Everyday', maskedNumber: '0001', balance: sgd(123456), availableBalance: sgd(123456) }] })),
  read('*/v1/payments/held', () => ({ data: [], toConfirm: [{ paymentId: `pmt_${'1'.padStart(26, '0')}`, type: 'FAST_TRANSFER', fromAccountId: '100-1', amount: sgd(777700), createdAt: new Date().toISOString(), confirmBy: new Date(Date.now() + 3_600_000).toISOString(), state: 'WAITING', payeeNameMasked: 'Rohan N***' }] })),
  read('*/v1/payments/limits', () => ({ limits: [{ limitType: 'SG_P2P', currency: 'SGD', bankMaximum: sgd(500000), limit: sgd(432100), used: sgd(0) }] })),
  read('*/v1/payments/methods', () => ({ methods: [] })),
  read('*/v1/payments/alerts', () => ({ data: [], hasNext: false })),
  read('*/v1/payments/payees', () => ({ data: [{ payeeId: `pye_${'1'.padStart(26, '0')}`, name: 'Rohan', accountId: '100-9', thirdParty: true, addedAt: '2026-12-01T00:00:00Z' }] })),
  read('*/v1/payments/accounts/:id/activity', () => ({ data: [{ entryId: 'e1', reference: 'e1', description: 'Kopi Corner', direction: 'DEBIT', amount: sgd(500), bookingDate: '2026-12-20', postedAt: '2026-12-20T03:00:00Z' }], hasNext: false })),
  http.post('*/v1/sessions', async ({ request }) => {
    who = ((await request.json()) as { username: string }).username as 'satish' | 'meiling';
    over = false;
    return HttpResponse.json({ displayName: who }, { status: 201 });
  }),
  http.delete('*/v1/sessions/current', () => {
    who = null;
    return new HttpResponse(null, { status: 204 });
  }),
  http.all('*', () => (who ? problem(404, 'NOT_FOUND') : problem(401, 'UNAUTHENTICATED'))),
);

beforeAll(() => server.listen());
afterAll(() => server.close());
beforeEach(() => {
  who = null;
  hang = false;
  over = false;
  localStorage.clear();
  vi.stubGlobal('EventSource', FakeEventSource);
});
afterEach(() => {
  cleanup();
  FakeEventSource.reset();
  vi.unstubAllGlobals();
});

type User = ReturnType<typeof userEvent.setup>;
async function signIn(user: User, name: string) {
  await user.type(await screen.findByLabelText('Username'), name);
  await user.type(screen.getByLabelText('Password'), 'x');
  await user.click(screen.getByRole('button', { name: 'Log in' }));
  await screen.findByRole('navigation', { name: 'Main' });
}
const tab = (user: User, name: string) => user.click(screen.getByRole('button', { name }));

async function openLimits(user: User) {
  await tab(user, 'Profile');
  await user.click(screen.getByRole('button', { name: /limits/i }));
}

async function firstCustomer(user: User) {
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <App />
    </QueryClientProvider>,
  );
  await signIn(user, 'satish');
  await screen.findByRole('heading', { name: /Satish/ });
  await tab(user, 'Activity');
  await screen.findByText(/Kopi Corner/);
  await tab(user, 'Payees');
  await screen.findAllByText(/Rohan/);
  await openLimits(user);
  await screen.findByText(/S\$4,321\.00/);
  await user.click(screen.getByRole('button', { name: 'Back' }));
  await tab(user, 'Home');
}

/** Every place that reads again, with the answers still out. */
async function secondSeesNothing(user: User) {
  hang = true;
  await signIn(user, 'meiling');
  for (const name of ['Home', 'Activity', 'Payees', 'Home']) {
    await tab(user, name);
    expect(document.body.textContent, name).not.toMatch(FIRST);
  }
  await openLimits(user);
  await act(() => new Promise((r) => setTimeout(r, 50)));
  expect(document.body.textContent).not.toMatch(FIRST);
}

const expire = async () => {
  over = true;
  act(() => void window.dispatchEvent(new Event('visibilitychange')));
  await screen.findByLabelText('Username');
};

describe('one customer after the other on one device', () => {
  it('after the session expired', async () => {
    const user = userEvent.setup();
    await firstCustomer(user);
    await expire();
    await secondSeesNothing(user);
  });

  it('after signing out', async () => {
    const user = userEvent.setup();
    await firstCustomer(user);
    await tab(user, 'Profile');
    await user.click(screen.getByRole('button', { name: 'Log out' }));
    await screen.findByLabelText('Username');
    await secondSeesNothing(user);
  });

  it('also when the first customer was seeing data that could not be refreshed', async () => {
    const user = userEvent.setup();
    await firstCustomer(user);
    server.use(http.get('*/v1/home', () => problem(503, 'SERVICE_UNAVAILABLE'), { once: true }));
    act(() => void window.dispatchEvent(new Event('visibilitychange')));
    expect(await screen.findByText(/could not refresh this/i)).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: /Satish/ })).toBeInTheDocument();
    await expire();
    await secondSeesNothing(user);
  });

  it('after another tab signed in as somebody else', async () => {
    const user = userEvent.setup();
    await firstCustomer(user);
    hang = true;
    const other = new BroadcastChannel('customer-session');
    other.postMessage('started');
    await waitFor(() => expect(document.body.textContent).not.toMatch(FIRST));
    other.close();
  });

  it('closes the stream when the session ends', async () => {
    const user = userEvent.setup();
    await firstCustomer(user);
    expect(FakeEventSource.instances.some((s) => !s.closed)).toBe(true);
    await expire();
    expect(FakeEventSource.instances.every((s) => s.closed)).toBe(true);
  });
});
