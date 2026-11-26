import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, cleanup, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import { App } from '../App';
import { createMockBank } from './mockBank';
import { FakeEventSource } from './fakeEventSource';

const PMT1 = `pmt_${'1'.padStart(26, '0')}`;
const bank = createMockBank({ manual: true });
const server = setupServer(...bank.handlers);

beforeAll(() => server.listen({ onUnhandledFrame: 'error' }));
afterAll(() => server.close());
beforeEach(() => bank.reset());
afterEach(() => {
  cleanup();
  server.resetHandlers();
  FakeEventSource.reset();
  vi.unstubAllGlobals();
});

function renderApp() {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={qc}>
      <App />
    </QueryClientProvider>,
  );
}

async function signIn(user: ReturnType<typeof userEvent.setup>, password = 'Alice-demo-1') {
  await user.type(await screen.findByLabelText('Username'), 'alice');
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
    expect(await screen.findByText('Alice Tan')).toBeInTheDocument();
    expect(screen.getByText('S$5,000.00')).toBeInTheDocument();
    expect(screen.getByText('S$10,000.00')).toBeInTheDocument();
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

  it('other tabs show a calm holding state, not a broken page', async () => {
    const user = userEvent.setup();
    renderApp();
    await signIn(user);
    await user.click(await screen.findByRole('button', { name: 'Activity' }));
    expect(screen.getByText('Coming in the next release')).toBeInTheDocument();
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

    const stream = FakeEventSource.instances[0];
    expect(stream?.url).toBe('/v1/payments/stream');
    bank.release(PMT1);
    act(() => stream?.emit(bank.finalOf(PMT1)));

    expect(await screen.findByText('Moved')).toBeInTheDocument();
    const receipt = screen.getByRole('button', { name: 'Done' }).closest('.view') as HTMLElement;
    expect(await within(receipt).findByText('S$4,900.00')).toBeInTheDocument();
    expect(within(receipt).getByText('S$10,100.00')).toBeInTheDocument();
    expect(within(receipt).getByText('Top up savings')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Done' }));
    expect(await screen.findByText('S$4,900.00')).toBeInTheDocument();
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

  it('shows the rule message in plain words when the limit is exceeded', async () => {
    vi.stubGlobal('EventSource', FakeEventSource);
    const user = userEvent.setup();
    renderApp();
    await signIn(user);
    await openTransfer(user);
    await enterAmount(user, '6000');
    await user.click(screen.getByRole('button', { name: 'Move S$6,000.00' }));
    await screen.findByText('Moving S$6,000.00');
    bank.release(PMT1);
    act(() => FakeEventSource.instances[0]?.emit(bank.finalOf(PMT1)));
    expect(await screen.findByText('Over your daily limit')).toBeInTheDocument();
    expect(screen.getByText("This payment would take today's total above your daily limit.")).toBeInTheDocument();
    expect(screen.getByText('Your money was not moved.')).toBeInTheDocument();
    await waitFor(() => expect(screen.getByRole('button', { name: 'Change amount' })).toBeInTheDocument());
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
    expect(await screen.findByRole('alert')).toHaveTextContent('Nothing was moved');
    await user.click(screen.getByRole('button', { name: 'Move S$100.00' }));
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
    await screen.findByText('Alice Tan');
    expect(bank.seen.traceparents.every((h) => /^00-[0-9a-f]{32}-[0-9a-f]{16}-01$/.test(h))).toBe(true);
  });
});
