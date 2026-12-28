import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, cleanup, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import { App } from '../App';
import { createMockBank } from './mockBank';
import { setClock } from '../clock';
import { FakeEventSource } from './fakeEventSource';

const PMT1 = `pmt_${'1'.padStart(26, '0')}`;
const bank = createMockBank({ manual: true });
const server = setupServer(...bank.handlers);

beforeAll(() => server.listen({ onUnhandledFrame: 'error' }));
afterAll(() => server.close());
beforeEach(() => {
  bank.reset();
  // 2:19 pm in Singapore: the afternoon sky, and 9 h 41 min until the limit refills at midnight.
  setClock(() => new Date('2026-11-27T14:19:00+08:00'));
});
afterEach(() => {
  cleanup();
  server.resetHandlers();
  FakeEventSource.reset();
  vi.unstubAllGlobals();
  setClock(null);
});

function renderApp() {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={qc}>
      <App />
    </QueryClientProvider>,
  );
}

async function signIn(user: ReturnType<typeof userEvent.setup>, password = 'Satish-demo-1') {
  await user.type(await screen.findByLabelText('Username'), 'satish');
  await user.type(screen.getByLabelText('Password'), password);
  await user.click(screen.getByRole('button', { name: 'Log in' }));
}

async function openTransfer(user: ReturnType<typeof userEvent.setup>) {
  await user.click(await screen.findByRole('button', { name: 'Transfer' }));
  await user.click(await screen.findByRole('button', { name: 'Continue' }));
}

async function enterAmount(user: ReturnType<typeof userEvent.setup>, digits: string) {
  for (const d of digits) await user.click(screen.getByRole('button', { name: d === '.' ? 'Decimal point' : d }));
  await user.click(screen.getByRole('button', { name: 'Review' }));
}

describe('sign in (#10)', () => {
  it('a lost connection at sign-in says so instead of failing without a word', async () => {
    const user = userEvent.setup();
    server.use(http.post('*/v1/sessions', () => HttpResponse.error()));
    renderApp();
    await user.type(await screen.findByLabelText('Username'), 'satish');
    await user.type(screen.getByLabelText('Password'), 'x');
    await user.click(screen.getByRole('button', { name: 'Log in' }));
    expect(await screen.findByRole('alert')).toBeInTheDocument();
  });

  it('a wrong password shows an error and no session', async () => {
    const user = userEvent.setup();
    renderApp();
    await signIn(user, 'nope');
    expect(await screen.findByRole('alert')).toHaveTextContent('That username or password is not right');
    expect(screen.queryByRole('navigation')).not.toBeInTheDocument();
  });

  it('a seeded customer signs in and sees home with SGD balances (#11)', async () => {
    const user = userEvent.setup();
    renderApp();
    await signIn(user);
    expect(await screen.findByRole('heading', { name: 'Good afternoon, Satish' })).toBeInTheDocument();
    const accounts = await screen.findByRole('list', { name: 'Your accounts' });
    expect(within(accounts).getByText('S$5,000.00')).toBeInTheDocument();
    expect(within(accounts).getByText('S$10,000.00')).toBeInTheDocument();
    expect(within(screen.getByRole('region', { name: 'Balance' })).getByText('S$5,000.00')).toBeInTheDocument();
    expect(screen.getByRole('navigation', { name: 'Main' })).toBeInTheDocument();
  });

  it('logging out returns to the sign-in screen', async () => {
    const user = userEvent.setup();
    renderApp();
    await signIn(user);
    await user.click(await screen.findByRole('button', { name: 'Profile' }));
    await user.click(screen.getByRole('button', { name: 'Log out' }));
    expect(await screen.findByLabelText('Username')).toBeInTheDocument();
  });

  it('Activity with no entries says so calmly, not a broken page', async () => {
    const user = userEvent.setup();
    renderApp();
    await signIn(user);
    await user.click(await screen.findByRole('button', { name: 'Activity' }));
    expect(await screen.findByText('No activity yet')).toBeInTheDocument();
  });
});

describe('internal transfer (#12) with pushed status (#13)', () => {
  it('moves SGD 100, shows pending then the receipt by push, and refreshes balances', async () => {
    vi.stubGlobal('EventSource', FakeEventSource);
    const user = userEvent.setup();
    renderApp();
    await signIn(user);
    await openTransfer(user);
    await enterAmount(user, '100');
    await user.click(screen.getByRole('button', { name: 'Move S$100.00' }));

    expect(await screen.findByText('Moving S$100.00')).toBeInTheDocument();
    expect(screen.getByText('Updating live')).toBeInTheDocument();
    expect(bank.seen.idempotencyKeys).toHaveLength(1);
    expect(bank.seen.idempotencyKeys[0]).toMatch(/^[0-9a-f-]{36}$/);

    const stream = FakeEventSource.instances.find((s) => !s.closed);
    expect(stream?.url).toBe('/v1/payments/stream');
    bank.release(PMT1);
    act(() => stream?.emit(bank.finalOf(PMT1)));

    expect(await screen.findByText('Moved')).toBeInTheDocument();
    const receipt = screen.getByRole('button', { name: 'Done' }).closest('.view') as HTMLElement;
    expect(await within(receipt).findByText('S$4,900.00')).toBeInTheDocument();
    expect(within(receipt).getByText('S$10,100.00')).toBeInTheDocument();
    expect(within(receipt).getByText('Top up savings')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Done' }));
    expect(await within(await screen.findByRole('list', { name: 'Your accounts' })).findByText('S$4,900.00')).toBeInTheDocument();
  });

  it('falls back to polling when push is unavailable', async () => {
    const user = userEvent.setup();
    renderApp(); // jsdom has no EventSource, so the hook polls the status resource
    await signIn(user);
    await openTransfer(user);
    await enterAmount(user, '25.5');
    await user.click(screen.getByRole('button', { name: 'Move S$25.50' }));
    expect(await screen.findByText('Checking for the result')).toBeInTheDocument();
    bank.release(PMT1);
    expect(await screen.findByText('Moved', undefined, { timeout: 5000 })).toBeInTheDocument();
  });

  it('over the limit: shows what is left today and when it refills, and sends the rest in one tap', async () => {
    vi.stubGlobal('EventSource', FakeEventSource);
    const user = userEvent.setup();
    renderApp();
    await signIn(user);
    await openTransfer(user);
    await enterAmount(user, '6000');
    await user.click(screen.getByRole('button', { name: 'Move S$6,000.00' }));
    await screen.findByText('Moving S$6,000.00');
    bank.release(PMT1);
    act(() => FakeEventSource.instances.find((s) => !s.closed)?.emit(bank.finalOf(PMT1)));

    const alert = await screen.findByRole('alert');
    expect(within(alert).getByText('Nothing was sent')).toBeInTheDocument();
    expect(within(alert).getByRole('heading', { name: 'S$6,000 is more than today allows' })).toBeInTheDocument();
    expect(alert).toHaveTextContent('You can still send S$3,000 to Savings today.');
    expect(screen.getByText('Daily limit').nextElementSibling).toHaveTextContent('S$3,000');
    expect(screen.getByText('Sent today').nextElementSibling).toHaveTextContent('S$0');
    expect(screen.getByText(/Your limit refills at midnight/)).toHaveTextContent('Your limit refills at midnight, in 9 h 41 min.');
    expect(screen.queryByText(/Split/)).not.toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Send S$3,000 now' }));
    expect(screen.getByRole('status', { name: 'Amount 3000' })).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Review' }));
    expect(screen.getByRole('button', { name: 'Move S$3,000.00' })).toBeInTheDocument();
  });

  it('over the limit: the push has no limit, so the screen reads it from the payment', async () => {
    vi.stubGlobal('EventSource', FakeEventSource);
    const user = userEvent.setup();
    renderApp();
    await signIn(user);
    await openTransfer(user);
    await enterAmount(user, '6000');
    await user.click(screen.getByRole('button', { name: 'Move S$6,000.00' }));
    await screen.findByText('Moving S$6,000.00');
    bank.release(PMT1);
    const { limit: _omitted, ...pushed } = bank.finalOf(PMT1) ?? {};
    expect(_omitted).toBeDefined();
    act(() => FakeEventSource.instances.find((s) => !s.closed)?.emit(pushed));
    expect(await screen.findByRole('button', { name: 'Send S$3,000 now' })).toBeInTheDocument();
    expect(screen.getByRole('alert')).toHaveTextContent('You can still send S$3,000 to Savings today.');
  });

  it('over the limit without the limit details: plain words and a way back, no invented numbers', async () => {
    const plain = createMockBank({ manual: true, withLimit: false });
    server.use(...plain.handlers);
    vi.stubGlobal('EventSource', FakeEventSource);
    const user = userEvent.setup();
    renderApp();
    await signIn(user);
    await openTransfer(user);
    await enterAmount(user, '6000');
    await user.click(screen.getByRole('button', { name: 'Move S$6,000.00' }));
    await screen.findByText('Moving S$6,000.00');
    plain.release(PMT1);
    act(() => FakeEventSource.instances.find((s) => !s.closed)?.emit(plain.finalOf(PMT1)));
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('This payment would take today past your daily limit.');
    expect(screen.getByText('Your limit refills at midnight.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /^Send S\$/ })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Change amount' })).toBeInTheDocument();
  });

  it('a retry after a failed send reuses the idempotency key, so nothing posts twice', async () => {
    const user = userEvent.setup();
    renderApp();
    await signIn(user);
    await openTransfer(user);
    await enterAmount(user, '100');
    server.use(http.post('*/v1/payments', ({ request }) => {
      bank.seen.idempotencyKeys.push(request.headers.get('Idempotency-Key') ?? '');
      return HttpResponse.json({ title: 'Unavailable', status: 503, code: 'UNAVAILABLE' }, { status: 503 });
    }, { once: true }));
    await user.click(screen.getByRole('button', { name: 'Move S$100.00' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('We do not know yet if this was sent.');
    await user.click(screen.getByRole('button', { name: 'Try again' }));
    await screen.findByText('Moving S$100.00');
    const [first, second] = bank.seen.idempotencyKeys;
    expect(first).toBeTruthy();
    expect(second).toBe(first);
    expect(bank.seen.posts).toBe(1);
  });

  it('sends a traceparent on every request', async () => {
    const user = userEvent.setup();
    renderApp();
    await signIn(user);
    await screen.findByRole('heading', { name: /Satish/ });
    expect(bank.seen.traceparents.every((h) => /^00-[0-9a-f]{32}-[0-9a-f]{16}-01$/.test(h))).toBe(true);
  });
});

describe('the Pay page follows what the bank configures (#681, #682)', () => {
  it('pays a mobile number from the Family allowance row under the bank\'s name, with that payment type', async () => {
    vi.stubGlobal('EventSource', FakeEventSource);
    const user = userEvent.setup();
    renderApp();
    await signIn(user);
    await user.click(await screen.findByRole('button', { name: 'Pay' }));
    await user.click(await screen.findByRole('button', { name: /Family allowance/ }));
    expect(await screen.findByRole('heading', { name: 'Family allowance' })).toBeVisible();
    // Mobile numbers only, as the bank profile says: no other kind to choose.
    expect(screen.queryByRole('button', { name: 'NRIC/FIN' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'UEN' })).toBeNull();
    await user.type(screen.getByLabelText('Mobile'), '91234567');
    await user.click(screen.getByRole('button', { name: 'Check the name' }));
    expect(await screen.findByTestId('lookup-name')).toHaveTextContent('Mei Ling T.');
    expect(screen.getByRole('heading', { name: 'Family allowance' })).toBeVisible();
    await user.click(screen.getByRole('button', { name: 'Continue' }));
    await enterAmount(user, '50');
    await user.click(await screen.findByRole('button', { name: /Send S\$50\.00/ }));
    await waitFor(() => expect(bank.seen.bodies.at(-1)).toMatchObject({ type: 'FAMILY_ALLOWANCE', lookupId: `plk_${'1'.padStart(26, '0')}`, amount: { currency: 'SGD', amountMinor: 5000 } }));
  });

  it('still offers every kind on the PayNow row, also after Family allowance was opened', async () => {
    const user = userEvent.setup();
    renderApp();
    await signIn(user);
    await user.click(await screen.findByRole('button', { name: 'Pay' }));
    await user.click(await screen.findByRole('button', { name: /Family allowance/ }));
    await user.click(await screen.findByRole('button', { name: 'Back' }));
    await user.click(await screen.findByRole('button', { name: 'Pay' }));
    await user.click(await screen.findByRole('button', { name: /^PayNow/ }));
    for (const name of ['Mobile', 'NRIC/FIN', 'UEN']) expect(await screen.findByRole('button', { name })).toBeEnabled();
  });

  it('offers direct debits on the Pay page with no hidden setting, because the bank does', async () => {
    const user = userEvent.setup();
    renderApp();
    await signIn(user);
    await user.click(await screen.findByRole('button', { name: 'Pay' }));
    expect(await screen.findByRole('button', { name: /Direct debits/ })).toBeEnabled();
  });

  it('says so when the ways to pay cannot be read, after one more try, and reads them again on the next visit', async () => {
    let asked = 0;
    let down = true;
    server.use(http.get('*/v1/payments/methods', () => {
      asked += 1;
      return down ? HttpResponse.json({ status: 503, code: 'SERVICE_UNAVAILABLE' }, { status: 503 }) : HttpResponse.json(bank.methods);
    }));
    const user = userEvent.setup();
    renderApp();
    await signIn(user);
    // The first visit may join a read that sign-in started, so only the next visit is counted, once that read is over.
    await user.click(await screen.findByRole('button', { name: 'Pay' }));
    expect(await screen.findByText('We could not load the ways to pay. Some may be missing, and some shown here may be off for now.', undefined, { timeout: 5000 })).toBeInTheDocument();
    expect(await screen.findByRole('button', { name: 'Trying again' })).toBeInTheDocument();
    expect(await screen.findByRole('button', { name: 'Try again' }, { timeout: 5000 })).toBeInTheDocument();
    const before = asked;
    await user.click(screen.getByRole('button', { name: 'Home' }));
    await user.click(screen.getByRole('button', { name: 'Pay' }));
    // The rows can be used while this visit's read is still out: no loading rows a second time.
    expect(await screen.findByRole('button', { name: 'Trying again' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /To an account number/ })).toBeEnabled();
    expect(await screen.findByRole('button', { name: 'Try again' }, { timeout: 5000 })).toBeInTheDocument();
    expect(asked).toBe(before + 2);
    expect(screen.getByRole('button', { name: /To an account number/ })).toBeEnabled();
    down = false;
    await user.click(screen.getByRole('button', { name: 'Home' }));
    await user.click(screen.getByRole('button', { name: 'Pay' }));
    expect(await screen.findByRole('button', { name: /Direct debits/ })).toBeEnabled();
    expect(screen.queryByText(/some shown here may be off/)).toBeNull();
  }, 15_000);

  it('shows the ways to pay it knows when the bank does not answer in time', async () => {
    server.use(http.get('*/v1/payments/methods', () => new Promise<never>(() => undefined)));
    const user = userEvent.setup();
    renderApp();
    await signIn(user);
    await user.click(await screen.findByRole('button', { name: 'Pay' }));
    expect(await screen.findByRole('button', { name: /To an account number/ }, { timeout: 4500 })).toBeEnabled();
    expect(screen.getByText(/some shown here may be off/)).toBeInTheDocument();
  }, 15_000);

  it('says that an earlier list may be out of date when it cannot be read again', async () => {
    const user = userEvent.setup();
    renderApp();
    await signIn(user);
    await user.click(await screen.findByRole('button', { name: 'Pay' }));
    expect(await screen.findByRole('button', { name: /Direct debits/ })).toBeEnabled();
    server.use(http.get('*/v1/payments/methods', () => HttpResponse.json({ status: 503, code: 'SERVICE_UNAVAILABLE' }, { status: 503 })));
    await user.click(screen.getByRole('button', { name: 'Home' }));
    await user.click(screen.getByRole('button', { name: 'Pay' }));
    expect(await screen.findByText(/some shown here may be off/, undefined, { timeout: 5000 })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Direct debits/ })).toBeEnabled();
  }, 15_000);

  it('keeps the rows, the message and the focus while the ways to pay are read again, then moves on to the title', async () => {
    let answer: (() => void) | null = null;
    let hold = false;
    server.use(http.get('*/v1/payments/methods', async () => {
      if (!hold) return HttpResponse.json({ status: 403, code: 'SERVICE_UNAVAILABLE' }, { status: 403 });
      await new Promise<void>((ok) => { answer = ok; });
      return HttpResponse.json(bank.methods);
    }));
    const user = userEvent.setup();
    renderApp();
    await signIn(user);
    await user.click(await screen.findByRole('button', { name: 'Pay' }));
    const again = await screen.findByRole('button', { name: 'Try again' });
    await waitFor(() => expect(again).toHaveAttribute('aria-disabled', 'false'));
    hold = true;
    await user.click(again);
    expect(await screen.findByRole('button', { name: 'Trying again' })).toHaveFocus();
    expect(screen.getByRole('button', { name: /To an account number/ })).toBeEnabled();
    expect(screen.getByText(/some shown here may be off/)).toBeInTheDocument();
    await waitFor(() => expect(answer).not.toBeNull());
    answer!();
    expect(await screen.findByRole('button', { name: /Direct debits/ })).toBeEnabled();
    expect(screen.queryByText(/some shown here may be off/)).toBeNull();
    expect(screen.getByRole('heading', { name: 'Pay' })).toHaveFocus();
  }, 15_000);

  it('does not offer direct debits when the bank has them off', async () => {
    server.use(http.get('*/v1/payments/methods', () => HttpResponse.json({ ...bank.methods, directDebitsOffered: false })));
    const user = userEvent.setup();
    renderApp();
    await signIn(user);
    await user.click(await screen.findByRole('button', { name: 'Pay' }));
    await screen.findByRole('button', { name: /Family allowance/ });
    expect(screen.queryByRole('button', { name: /Direct debits/ })).toBeNull();
  });
});
