import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, cleanup, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { delay, http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import { customerApi, nextSession, paymentsApi } from './api/client';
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
/** How the bank answers a log-out it cannot do, and how often it was asked. */
let refuse: 429 | 503 | 'offline' | null = null;
let closes = 0;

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
    closes += 1;
    if (refuse === 'offline') return HttpResponse.error();
    if (refuse) return HttpResponse.json({ status: refuse, title: 'x' }, { status: refuse, headers: { 'Content-Type': 'application/problem+json', ...(refuse === 429 ? { 'Retry-After': '30' } : {}) } });
    if (!who) return problem(401, 'UNAUTHENTICATED');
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
  refuse = null;
  closes = 0;
  localStorage.clear();
  vi.stubGlobal('EventSource', FakeEventSource);
});
afterEach(() => {
  vi.useRealTimers();
  cleanup();
  FakeEventSource.reset();
  server.resetHandlers();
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

const openApp = () =>
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <App />
    </QueryClientProvider>,
  );

async function firstCustomer(user: User) {
  openApp();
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

const logOut = async (user: User) => {
  await tab(user, 'Profile');
  await user.click(screen.getByRole('button', { name: 'Log out' }));
};
const NOT_YET = 'We could not log you out yet';
const nothingShown = () => {
  expect(document.body.textContent).not.toMatch(FIRST);
  expect(screen.queryByRole('navigation')).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Log in' })).not.toBeInTheDocument();
};

describe('a log-out the bank has not done (#716)', () => {
  it.each([429, 503, 'offline'] as const)('%s: nothing of the customer is shown, no log-in, and a reload does not open the account', async (how) => {
    const user = userEvent.setup();
    await firstCustomer(user);
    refuse = how;
    await logOut(user);
    expect(await screen.findByRole('heading', { name: NOT_YET })).toBeInTheDocument();
    expect(screen.getByText('Your details are off this screen. Keep this page open while we try again.')).toBeInTheDocument();
    nothingShown();

    cleanup();
    FakeEventSource.reset();
    openApp();
    nothingShown();
    expect(await screen.findByRole('heading', { name: NOT_YET })).toBeInTheDocument();
    nothingShown();

    refuse = null;
    await user.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByLabelText('Username')).toBeInTheDocument();
    expect(screen.queryByText(/session has ended/i)).not.toBeInTheDocument();
    expect(who).toBeNull();

    cleanup();
    openApp();
    expect(await screen.findByLabelText('Username')).toBeInTheDocument();
    await secondSeesNothing(user);
  });

  it('clears the screen at once, says so after 5 seconds without an answer, and goes on trying by itself', async () => {
    const user = userEvent.setup();
    await firstCustomer(user);
    await tab(user, 'Profile');
    vi.useFakeTimers({ shouldAdvanceTime: true });
    server.use(http.delete('*/v1/sessions/current', async () => { closes += 1; await delay('infinite'); }));
    act(() => screen.getByRole('button', { name: 'Log out' }).click());
    expect(screen.getByRole('status')).toHaveTextContent('Logging you out');
    nothingShown();
    await act(() => vi.advanceTimersByTimeAsync(5100));
    expect(screen.getByRole('heading', { name: NOT_YET })).toBeInTheDocument();
    server.resetHandlers();
    refuse = 429;
    // The first try is given up after 10 s, the next is 5 s later; then the bank asks for 30 s.
    await act(() => vi.advanceTimersByTimeAsync(10_500));
    expect(closes).toBe(2);
    await act(() => vi.advanceTimersByTimeAsync(28_000));
    expect(closes).toBe(2);
    refuse = null;
    await act(() => vi.advanceTimersByTimeAsync(3000));
    expect(closes).toBe(3);
    vi.useRealTimers();
    expect(await screen.findByLabelText('Username')).toBeInTheDocument();
  });

  it('a page the browser kept and shows again goes on with the log-out', async () => {
    const user = userEvent.setup();
    await firstCustomer(user);
    refuse = 503;
    localStorage.setItem('sign-out-wanted', 'asked');
    act(() => void window.dispatchEvent(Object.assign(new Event('pageshow'), { persisted: true })));
    nothingShown();
    expect(await screen.findByRole('heading', { name: NOT_YET })).toBeInTheDocument();
  });

  it('another tab clears too and helps to end the session', async () => {
    const user = userEvent.setup();
    await firstCustomer(user);
    refuse = 503;
    localStorage.setItem('sign-out-wanted', 'asked');
    const other = new BroadcastChannel('customer-session');
    other.postMessage('ended');
    expect(await screen.findByRole('heading', { name: NOT_YET })).toBeInTheDocument();
    nothingShown();
    // The other tab got it done.
    who = null;
    localStorage.removeItem('sign-out-wanted');
    localStorage.removeItem('session-started');
    const asked = closes;
    other.postMessage('ended');
    expect(await screen.findByLabelText('Username')).toBeInTheDocument();
    await act(() => new Promise((r) => setTimeout(r, 50)));
    expect(closes).toBe(asked);
    other.close();
  });

  it('the tab that logs out leaves nothing on the device before it tells the others, and asks the bank once', async () => {
    const user = userEvent.setup();
    await firstCustomer(user);
    const kept: unknown[] = [];
    const post = vi.spyOn(BroadcastChannel.prototype, 'postMessage').mockImplementation(() => void kept.push([localStorage.getItem('sign-out-wanted'), localStorage.getItem('session-started')]));
    await logOut(user);
    expect(await screen.findByLabelText('Username')).toBeInTheDocument();
    post.mockRestore();
    expect(kept.at(-1)).toEqual([null, null]);
    expect(closes).toBe(1);
  });
});

describe('the end of a session by its time, and late answers (#716)', () => {
  it('leaves the screen when the time is over, also without a connection', async () => {
    const user = userEvent.setup();
    await firstCustomer(user);
    refuse = 'offline';
    vi.useFakeTimers({ now: Date.now() + 29 * 60_000, toFake: ['Date'] });
    act(() => void document.dispatchEvent(new Event('visibilitychange')));
    expect(screen.getByRole('navigation', { name: 'Main' })).toBeInTheDocument();
    vi.setSystemTime(Date.now() + 2 * 60_000);
    act(() => void document.dispatchEvent(new Event('visibilitychange')));
    nothingShown();
    expect(await screen.findByRole('heading', { name: NOT_YET })).toBeInTheDocument();
    refuse = null;
    await user.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByText('Your session has ended. Please log in again to continue.')).toBeInTheDocument();
  });

  it('a payments read refused twice: the bank closes the session before log-in is offered, and a reload stays on log-in', async () => {
    const user = userEvent.setup();
    await firstCustomer(user);
    refuse = 503;
    // The bank still has the session: only this one service refuses it.
    server.use(http.get('*/v1/payments/payees', () => problem(401, 'UNAUTHENTICATED')));
    await act(async () => expect((await paymentsApi.GET('/v1/payments/payees')).response.status).toBe(401));
    nothingShown();
    expect(await screen.findByRole('heading', { name: NOT_YET })).toBeInTheDocument();
    refuse = null;
    await user.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByText('Your session has ended. Please log in again to continue.')).toBeInTheDocument();
    expect(who).toBeNull();

    cleanup();
    openApp();
    expect(await screen.findByLabelText('Username')).toBeInTheDocument();
    nothingShownButLogIn();
  });

  /** Opened again after 15 minutes: the payments reads are refused until Home, which answers later, has renewed the token. */
  const runOutToken = (home: () => Response) => {
    let renewed = false;
    const refused = { n: 0 };
    server.use(
      http.get('*/v1/home', async () => {
        await delay(200);
        const answer = home();
        renewed = answer.ok;
        return answer as HttpResponse<null>;
      }),
      http.get('*/v1/payments/*', () => {
        if (renewed) return undefined;
        refused.n += 1;
        return problem(401, 'UNAUTHENTICATED');
      }),
    );
    return refused;
  };
  const again = () => {
    cleanup();
    nextSession(); // a reload forgets what was called before
    FakeEventSource.reset();
    openApp();
  };

  it('a reload after 20 minutes with a token that ran out opens the account, and the lists fill', async () => {
    const user = userEvent.setup();
    await firstCustomer(user);
    localStorage.setItem('session-started', String(Date.now() - 20 * 60_000));
    const refused = runOutToken(() => HttpResponse.json({ displayName: 'Satish', accounts: [{ accountId: '100-1', name: 'Everyday', maskedNumber: '0001', balance: sgd(123456), availableBalance: sgd(123456) }] }));
    let logIn = false;
    const watch = new MutationObserver(() => (logIn ||= screen.queryByLabelText('Username') !== null));
    watch.observe(document.body, { childList: true, subtree: true });
    again();
    expect(await screen.findByRole('heading', { name: /Satish/ })).toBeInTheDocument();
    expect(await screen.findByText(/S\$7,777\.00/)).toBeInTheDocument();
    expect(refused.n).toBeGreaterThan(0);
    await tab(user, 'Activity');
    expect(await screen.findByText(/Kopi Corner/)).toBeInTheDocument();
    watch.disconnect();
    expect(logIn).toBe(false);
    expect(closes).toBe(0);
  });

  it.each([['only once: the account stays open', true], ['and refused again: the session ends at the bank', false]] as const)('a read sent before Home answered and refused after it is repeated, %s', async (_, good) => {
    const user = userEvent.setup();
    await firstCustomer(user);
    const held: string[] = [];
    let homeDone = false;
    server.use(
      http.get('*/v1/home', async () => { await delay(100); homeDone = true; return undefined; }),
      http.get('*/v1/payments/held', async () => {
        held.push(homeDone ? 'after' : 'before');
        if (held.length > 1 && good) return undefined;
        if (held.length === 1) await delay(300);
        return problem(401, 'UNAUTHENTICATED');
      }),
    );
    again();
    if (good) {
      expect(await screen.findByText(/S\$7,777\.00/)).toBeInTheDocument();
      expect(screen.queryByLabelText('Username')).not.toBeInTheDocument();
      expect(closes).toBe(0);
    } else {
      expect(await screen.findByText('Your session has ended. Please log in again to continue.')).toBeInTheDocument();
      expect(closes).toBe(1);
    }
    expect(held).toEqual(['before', 'after']);
  });

  it('Home refuses after a log-in on this device: the bank closes the session first, and a reload stays on log-in', async () => {
    const user = userEvent.setup();
    await firstCustomer(user);
    runOutToken(() => problem(401, 'UNAUTHENTICATED'));
    again();
    expect(await screen.findByLabelText('Username')).toBeInTheDocument();
    expect(closes).toBe(1);
    expect(who).toBeNull();
    server.resetHandlers();
    again();
    expect(await screen.findByLabelText('Username')).toBeInTheDocument();
    nothingShownButLogIn();
    expect(closes).toBe(1);
  });

  it('payments still refuse after Home has answered: the session ends at the bank', async () => {
    const user = userEvent.setup();
    await firstCustomer(user);
    server.use(http.get('*/v1/payments/*', () => problem(401, 'UNAUTHENTICATED')));
    again();
    expect(await screen.findByText('Your session has ended. Please log in again to continue.')).toBeInTheDocument();
    expect(closes).toBe(1);
  });

  /** The token has run out in an open tab: payments refuse until Home is read again, which renews it. */
  const tokenRunsOut = (home: () => Response | undefined = () => undefined) => {
    const calls = { home: 0, refused: 0 };
    let renewed = false;
    server.use(
      http.get('*/v1/home', async () => {
        calls.home += 1;
        await delay(100);
        const answer = home();
        renewed = !answer;
        return answer as HttpResponse<null> | undefined;
      }),
      ...['*/v1/payments', '*/v1/payments/*'].map((path) =>
        http.all(path, () => {
          if (renewed) return undefined;
          calls.refused += 1;
          return problem(401, 'UNAUTHENTICATED');
        }),
      ),
    );
    return calls;
  };
  const payees = () => paymentsApi.GET('/v1/payments/payees').then((a) => a.response.status);
  const limits = () => paymentsApi.GET('/v1/payments/limits').then((a) => a.response.status);

  it('a tab open for 20 minutes: refused reads ask Home once together and are made again, and the session goes on', async () => {
    const user = userEvent.setup();
    await firstCustomer(user);
    const calls = tokenRunsOut();
    expect(await Promise.all([payees(), limits(), payees()])).toEqual([200, 200, 200]);
    expect(calls).toEqual({ home: 1, refused: 3 });
    expect(screen.getByRole('heading', { name: /Satish/ })).toBeInTheDocument();
    expect(closes).toBe(0);
  });

  it('coming back to that tab reads Home and the lists together, and the session goes on', async () => {
    const user = userEvent.setup();
    await firstCustomer(user);
    await act(() => new Promise((r) => setTimeout(r, 3100))); // what was just read is not read again on focus
    const calls = tokenRunsOut();
    act(() => void window.dispatchEvent(new Event('visibilitychange')));
    await waitFor(() => expect(calls.refused).toBeGreaterThan(0));
    await new Promise((r) => setTimeout(r, 400));
    expect(screen.getByRole('heading', { name: /Satish/ })).toBeInTheDocument();
    expect(calls.home).toBe(1);
    expect(closes).toBe(0);
  });

  it('a read refused again after Home said yes ends the session: one check, one repeat, one log-out', async () => {
    const user = userEvent.setup();
    await firstCustomer(user);
    const calls = { home: 0, payees: 0 };
    server.use(
      http.get('*/v1/home', () => { calls.home += 1; return undefined; }),
      http.get('*/v1/payments/payees', () => { calls.payees += 1; return problem(401, 'UNAUTHENTICATED'); }),
    );
    void payees();
    expect(await screen.findByText('Your session has ended. Please log in again to continue.')).toBeInTheDocument();
    expect(calls).toEqual({ home: 1, payees: 2 });
    expect(closes).toBe(1);
  });

  it('a refused command is sent exactly once, and ends the session as before', async () => {
    const user = userEvent.setup();
    await firstCustomer(user);
    const calls = tokenRunsOut();
    const { response } = await paymentsApi.POST('/v1/payments', { body: {} as never, params: { header: { 'Idempotency-Key': 'k' } as never } });
    expect(response.status).toBe(401);
    expect(await screen.findByLabelText('Username')).toBeInTheDocument();
    expect(calls).toEqual({ home: 0, refused: 1 });
    expect(closes).toBe(1);
  });

  it('Home cannot tell: the session goes on, and what was refused is read again once Home answers', async () => {
    const user = userEvent.setup();
    await firstCustomer(user);
    await tab(user, 'Profile');
    let down = true;
    const calls = tokenRunsOut(() => (down ? problem(503, 'SERVICE_UNAVAILABLE') : undefined));
    await user.click(screen.getByRole('button', { name: /limits/i }));
    await act(() => new Promise((r) => setTimeout(r, 3100)));
    const asked = calls.home;
    expect(await payees()).toBe(401);
    expect(await payees()).toBe(401);
    // Home is not asked for each of them: it has its own pause.
    expect(calls.home - asked).toBeLessThanOrEqual(1);
    expect(screen.queryByLabelText('Username')).not.toBeInTheDocument();
    down = false;
    await waitFor(async () => expect(await payees()).toBe(200), { timeout: 9000, interval: 500 });
    expect(closes).toBe(0);
  }, 20_000);

  it('a refused read of the former customer is not made again in the session of the next one', async () => {
    const user = userEvent.setup();
    await firstCustomer(user);
    let homeSays: () => void = () => undefined;
    const slow = new Promise<void>((r) => (homeSays = r));
    let sent = 0;
    server.use(
      http.get('*/v1/home', async () => { await slow; return undefined; }, { once: true }),
      http.get('*/v1/payments/payees', () => { sent += 1; return problem(401, 'UNAUTHENTICATED'); }, { once: true }),
    );
    const late = paymentsApi.GET('/v1/payments/payees').then((a) => a.response.status, () => 'dropped');
    await waitFor(() => expect(sent).toBe(1));
    await logOut(user);
    await signIn(user, 'meiling');
    const seen: string[] = [];
    server.events.on('request:start', ({ request }) => void seen.push(new URL(request.url).pathname));
    homeSays();
    expect(await late).not.toBe(200);
    expect(seen).not.toContain('/v1/payments/payees');
    expect(screen.getByRole('navigation', { name: 'Main' })).toBeInTheDocument();
    server.events.removeAllListeners();
  });

  it('a first visit goes to log-in without asking the bank to close anything', async () => {
    openApp();
    expect(await screen.findByLabelText('Username')).toBeInTheDocument();
    expect(screen.queryByText(/session has ended/i)).not.toBeInTheDocument();
    expect(closes).toBe(0);
  });

  it('leaves the screen when the time is over, also when Home never loaded', async () => {
    const user = userEvent.setup();
    who = 'satish';
    server.use(http.get('*/v1/home', () => problem(503, 'SERVICE_UNAVAILABLE')));
    openApp();
    await user.click(within(await screen.findByRole('navigation', { name: 'Main' })).getByRole('button', { name: 'Payees' }));
    await screen.findAllByText(/Rohan/);
    refuse = 'offline';
    vi.useFakeTimers({ now: Date.now() + 40 * 60_000, toFake: ['Date'] });
    act(() => void document.dispatchEvent(new Event('visibilitychange')));
    nothingShown();
    expect(await screen.findByRole('heading', { name: NOT_YET })).toBeInTheDocument();
  });

  it('a tab that slept does not end the session that somebody opened since, by its time or by a late 401', async () => {
    for (const wake of ['time', '401']) {
      const user = userEvent.setup();
      await firstCustomer(user);
      const post = vi.spyOn(BroadcastChannel.prototype, 'postMessage');
      // Logged in again in another tab; its message did not reach this one.
      localStorage.setItem('session-started', String(Date.now() + 1));
      if (wake === 'time') {
        vi.useFakeTimers({ now: Date.now() + 31 * 60_000, toFake: ['Date'] });
        act(() => void document.dispatchEvent(new Event('visibilitychange')));
      } else {
        server.use(http.get('*/v1/payments/payees', () => problem(401, 'UNAUTHENTICATED')));
        await act(async () => void (await paymentsApi.GET('/v1/payments/payees')));
      }
      expect(await screen.findByRole('heading', { name: /Satish/ })).toBeInTheDocument();
      expect(closes).toBe(0);
      // The tab in use would start anew and lose what the customer typed.
      expect(post).not.toHaveBeenCalledWith('ended');
      post.mockRestore();
      vi.useRealTimers();
      cleanup();
      FakeEventSource.reset();
      localStorage.clear();
      who = null;
    }
  });

  it('a tab that slept during its log-out does not end the session that somebody opened since', async () => {
    const user = userEvent.setup();
    await firstCustomer(user);
    refuse = 503;
    await logOut(user);
    await screen.findByRole('heading', { name: NOT_YET });
    const asked = closes;
    // Another tab finished the log-out and somebody logged in; no message reached this one.
    refuse = null;
    localStorage.removeItem('sign-out-wanted');
    act(() => void window.dispatchEvent(new Event('online')));
    expect(await screen.findByRole('heading', { name: /Satish/ })).toBeInTheDocument();
    expect(closes).toBe(asked);
  });

  it('counts from the log-in, not from a reload', async () => {
    const user = userEvent.setup();
    await firstCustomer(user);
    cleanup();
    localStorage.setItem('session-started', String(Date.now() - 30 * 60_000 + 700));
    openApp();
    await screen.findByRole('heading', { name: /Satish/ });
    expect(await screen.findByLabelText('Username')).toBeInTheDocument();
    nothingShownButLogIn();
  });

  it('a late 401 of the first customer does not send the second one to log in', async () => {
    const user = userEvent.setup();
    await firstCustomer(user);
    let answer: () => void = () => undefined;
    const slow = new Promise<void>((r) => (answer = r));
    let asked = false;
    server.use(http.get('*/v1/home', async () => { asked = true; await slow; return problem(401, 'UNAUTHENTICATED'); }, { once: true }));
    const late = customerApi.GET('/v1/home');
    await waitFor(() => expect(asked).toBe(true));
    await logOut(user);
    await signIn(user, 'meiling');
    await screen.findByRole('heading', { name: /Satish/ }); // the stand-in greets everybody so
    answer();
    await act(async () => expect((await late).response.status).toBe(401));
    expect(screen.getByRole('navigation', { name: 'Main' })).toBeInTheDocument();
  });
});
const nothingShownButLogIn = () => expect(document.body.textContent).not.toMatch(FIRST);
