import { afterAll, afterEach, beforeAll, describe, expect, it } from 'vitest';
import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import type { DirectDebit } from '../../api/types';
import { DirectDebits } from './DirectDebits';

const sgd = (amountMinor: number) => ({ currency: 'SGD', amountMinor });
const pending = {
  mandateId: 'mdt_1',
  status: 'PENDING_APPROVAL',
  accountId: 'a1',
  billerId: 'b1',
  billerName: 'City Water',
  billerReference: '4821 0093 17',
  requestedLimit: sgd(30000),
  requestedAt: '2026-12-01T00:00:00Z',
  requestExpiresAt: '2099-12-08T00:00:00Z',
  suspended: false,
  cancelling: false,
  recentDebits: [],
} as unknown as DirectDebit;

/** What the edge limiter answers: the wait is in the header, and its raw words never reach the screen. */
const refused = (seconds: number) =>
  HttpResponse.json(
    { type: 'about:blank', title: 'Too many requests', status: 429, code: 'RATE_LIMITED', detail: `Retry after ${seconds} seconds` },
    { status: 429, headers: { 'Retry-After': String(seconds), 'Content-Type': 'application/problem+json' } },
  );

interface Sent {
  key: string | null;
  body: { perDebitLimit: { amountMinor: number }; stepUpToken: string };
}
const sent: Sent[] = [];
let answers: Array<() => Response> = [];
let verified = 0;
const server = setupServer(
  http.get('*/v1/payments/direct-debits', () => HttpResponse.json({ directDebits: [pending] })),
  http.post('*/v1/payments/step-ups', () => HttpResponse.json({ challengeId: 'sup_1', action: 'MANDATE_APPROVE', method: 'SMS_OTP', status: 'PENDING', expiresAt: new Date(Date.now() + 300_000).toISOString(), attemptsRemaining: 3 }, { status: 201 })),
  http.post('*/v1/payments/step-ups/sup_1/verify', () => HttpResponse.json({ challengeId: 'sup_1', status: 'VERIFIED', stepUpToken: `sut_${++verified}` })),
  http.post(/\/v1\/payments\/direct-debits\/mdt_1:approve$/, async ({ request }) => {
    sent.push({ key: request.headers.get('Idempotency-Key'), body: (await request.json()) as Sent['body'] });
    return (answers.shift() ?? (() => HttpResponse.json({ ...pending, status: 'ACTIVE', perDebitLimit: sgd(25000) })))();
  }),
);
beforeAll(() => server.listen({ onUnhandledFrame: 'error' }));
afterAll(() => server.close());
afterEach(() => {
  cleanup();
  sent.length = 0;
  answers = [];
  verified = 0;
});

const confirmCode = async () => {
  await userEvent.type(await screen.findByLabelText('Code'), '246810');
  await userEvent.click(screen.getByRole('button', { name: 'Confirm' }));
};

/** Chooses S$250.00 instead of the S$300.00 asked for, and approves it with a code. */
async function approve250() {
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <DirectDebits accounts={[]} onExit={() => undefined} />
    </QueryClientProvider>,
  );
  await userEvent.click(await screen.findByRole('button', { name: /City Water/ }));
  await userEvent.click(screen.getByRole('button', { name: 'Change the most each time' }));
  await userEvent.keyboard('{Backspace}{Backspace}{Backspace}{Backspace}{Backspace}{Backspace}250');
  await userEvent.click(screen.getByRole('button', { name: 'Save' }));
  await userEvent.click(screen.getByRole('button', { name: 'Approve' }));
  await confirmCode();
}

describe('direct debit approval refused because there were too many tries', () => {
  it('says this try did not go through and how long to wait, then sends the same approval again', async () => {
    answers = [() => refused(2)];
    await approve250();

    const notice = await screen.findByRole('alert');
    expect(notice).toHaveTextContent('Too many tries');
    expect(notice).toHaveTextContent('This try did not go through. Wait 2 seconds, then try again.');
    expect(notice).not.toHaveTextContent(/Retry after/);
    const retry = screen.getByRole('button', { name: 'Try again' });
    expect(retry).toBeDisabled();

    // The wait is announced once, and once more when it is over: no second-by-second count.
    expect(await screen.findByText('This try did not go through. You can try again now.', undefined, { timeout: 4000 })).toBeVisible();
    expect(retry).toBeEnabled();
    await userEvent.click(retry);

    expect(await screen.findByRole('heading', { name: 'Direct debit approved' })).toBeVisible();
    expect(sent).toHaveLength(2);
    expect(sent[1]).toEqual(sent[0]);
    expect(sent[0]?.body.perDebitLimit).toEqual(sgd(25000));
  });

  it('keeps the amount the customer chose when they go back instead', async () => {
    answers = [() => refused(30)];
    await approve250();
    await screen.findByRole('alert');
    await userEvent.click(screen.getByRole('button', { name: 'Back' }));
    expect(screen.getByRole('heading', { name: /City Water/ })).toBeVisible();
    expect(screen.getByText('S$250.00')).toBeVisible();
  });

  it('asks to confirm again when the first confirmation ran out during the wait', async () => {
    answers = [() => refused(1), () => HttpResponse.json({ status: 422, code: 'STEP_UP_INVALID', title: 'Invalid' }, { status: 422 })];
    await approve250();
    await screen.findByText('This try did not go through. You can try again now.', undefined, { timeout: 3000 });
    await userEvent.click(screen.getByRole('button', { name: 'Try again' }));
    await confirmCode();
    expect(await screen.findByRole('heading', { name: 'Direct debit approved' })).toBeVisible();
    expect(sent.map((s) => s.body.stepUpToken)).toEqual(['sut_1', 'sut_1', 'sut_2']);
    expect(sent[2]?.body.perDebitLimit).toEqual(sgd(25000));
  });

  it('holds the code sheet for the wait too, and says when to try again', async () => {
    let first = true;
    server.use(
      http.post('*/v1/payments/step-ups/sup_1/verify', () => {
        if (!first) return undefined;
        first = false;
        return refused(1);
      }),
    );
    await approve250();
    const note = await screen.findByRole('alert');
    expect(note).toHaveTextContent('Too many tries');
    expect(note).not.toHaveTextContent(/Retry after/);
    expect(await screen.findByText('This try did not go through. You can try again now.', undefined, { timeout: 3000 })).toBeVisible();
    expect(sent).toHaveLength(0);
    server.resetHandlers();
  });
});
