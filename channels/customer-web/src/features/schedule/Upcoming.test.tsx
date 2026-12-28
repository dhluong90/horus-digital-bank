import { QueryClientProvider } from '@tanstack/react-query';
import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import { afterAll, afterEach, beforeAll, expect, it, vi } from 'vitest';
import { createQueryClient } from '../../api/queryClient';
import { Upcoming } from './Upcoming';

const sgd = (amountMinor: number) => ({ currency: 'SGD', amountMinor });
const once = (n: number, payeeName: string, runsOn: string) => ({ paymentId: `pmt_${n}`, paymentType: 'SG_FAST_ACCOUNT', status: 'SCHEDULED', amount: sgd(n * 100), payeeName, runsOn });
const server = setupServer(
  http.get('*/v1/payments/billers', () => HttpResponse.json({ data: [] })),
  http.get('*/v1/payments/standing-instructions', () => HttpResponse.json({ data: [] })),
);
beforeAll(() => server.listen());
afterEach(() => {
  vi.useRealTimers();
  cleanup();
  server.resetHandlers();
});
afterAll(() => server.close());

const open = (over: Partial<Parameters<typeof Upcoming>[0]> = {}) =>
  render(
    <QueryClientProvider client={createQueryClient()}>
      <Upcoming accounts={[]} onPayAccount={() => undefined} onPayBill={() => undefined} onExit={() => undefined} {...over} />
    </QueryClientProvider>,
  );

it('lists the payments made on another device, every page of them, with the payee as the bank masks it', async () => {
  server.use(
    http.get('*/v1/payments/scheduled', ({ request }) =>
      new URL(request.url).searchParams.get('cursor') === 'c2'
        ? HttpResponse.json({ data: [once(20, 'Siti R***', '2027-02-01')], hasNext: false })
        : HttpResponse.json({ data: [once(10, 'Lim M*** L***', '2027-01-04')], nextCursor: 'c2', hasNext: true }),
    ),
  );
  open();
  expect(await screen.findByRole('button', { name: /Lim M\*\*\* L\*\*\*/ })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: /Siti R\*\*\*/ })).toBeInTheDocument();
});

it('offers both payments that can wait when nothing is scheduled', async () => {
  server.use(http.get('*/v1/payments/scheduled', () => HttpResponse.json({ data: [], hasNext: false })));
  const onPayAccount = vi.fn();
  const onPayBill = vi.fn();
  open({ onPayAccount, onPayBill });
  await screen.findByRole('heading', { name: 'Nothing scheduled' });
  await userEvent.click(screen.getByRole('button', { name: 'Pay an account number' }));
  await userEvent.click(screen.getByRole('button', { name: 'Pay a bill' }));
  expect(onPayAccount).toHaveBeenCalledOnce();
  expect(onPayBill).toHaveBeenCalledOnce();
});

it('does not say that nothing is scheduled when the list cannot be read', async () => {
  server.use(http.get('*/v1/payments/scheduled', () => HttpResponse.json({ status: 400 }, { status: 400 })));
  open();
  expect(await screen.findByText('We could not load your payments.')).toBeInTheDocument();
  expect(screen.queryByText('Nothing scheduled')).toBeNull();
});

it('names the payee of a plan, and shows the account only when the bank sends no name', async () => {
  const plan = { status: 'ACTIVE', paymentType: 'SG_FAST_ACCOUNT', amount: sgd(5000), payeeLabel: '••••6789', frequency: 'MONTHLY', interval: 1, count: 6, nextOccurrence: 1, nextRun: '2027-01-13' };
  server.use(
    http.get('*/v1/payments/scheduled', () => HttpResponse.json({ data: [], hasNext: false })),
    http.get('*/v1/payments/standing-instructions', () => HttpResponse.json({ data: [{ ...plan, instructionId: 'sti_1', payeeName: 'Lim M*** L***' }, { ...plan, instructionId: 'sti_2' }] })),
  );
  open();
  expect(await screen.findByRole('button', { name: /Account ••• 6789Every month, 6 payments/ })).toBeInTheDocument();
  await userEvent.click(screen.getByRole('button', { name: /Lim M\*\*\* L\*\*\*••• 6789 · Every month, 6 payments/ }));
  expect(await screen.findByText('Next payment', { selector: '.caps' })).toBeInTheDocument();
  expect(screen.getByText('Lim M*** L***')).toBeInTheDocument();
  expect(screen.getByText('••• 6789 · Every month, 6 payments')).toBeInTheDocument();
  // Two plans can go to one person, so the question names this one.
  await userEvent.click(screen.getByRole('button', { name: 'Stop this plan' }));
  expect(screen.getByRole('dialog', { name: 'Stop this repeating payment?' })).toHaveTextContent('S$50.00 every month to Lim M*** L***. No more will be sent.');
});

it.each([
  ['due today', '2027-01-13', true],
  ['due tomorrow', '2027-01-14', false],
])('stopping a plan %s: says that the payment of the day may be on its way only on that day', async (_what, nextRun, told) => {
  vi.useFakeTimers({ now: new Date('2027-01-12T17:00:00Z'), toFake: ['Date'] }); // 13 January, 01:00 in Singapore
  const plan = { instructionId: 'sti_1', status: 'ACTIVE', paymentType: 'SG_FAST_ACCOUNT', amount: sgd(5000), payeeLabel: '••••6789', frequency: 'MONTHLY', interval: 1, count: 6, nextOccurrence: 2, nextRun };
  server.use(
    http.get('*/v1/payments/scheduled', () => HttpResponse.json({ data: [], hasNext: false })),
    http.get('*/v1/payments/standing-instructions', () => HttpResponse.json({ data: [plan] })),
    http.post('*/v1/payments/standing-instructions/*', () => HttpResponse.json({ ...plan, status: 'STOPPED', nextRun: undefined })),
  );
  open();
  await userEvent.click(await screen.findByRole('button', { name: /Every month/ }));
  await userEvent.click(screen.getByRole('button', { name: 'Stop this plan' }));
  const words = /Today’s payment may already be on its way\. No more will be sent after it\./;
  expect(!!screen.queryByText(words)).toBe(told);
  await userEvent.click(screen.getByRole('button', { name: 'Stop payments' }));
  await screen.findByRole('heading', { name: 'Your payments have stopped' });
  expect(!!screen.queryByText(words)).toBe(told);
  expect(!!screen.queryByText('Not moved')).toBe(!told);
});

/** A plan as the customer sees it on the 12th, and the bank's answer to one change of it on the 13th. */
const changeOn13 = async (answer: object, press: string[]) => {
  vi.useFakeTimers({ now: new Date('2027-01-12T04:00:00Z'), toFake: ['Date'] });
  const plan = { instructionId: 'sti_1', status: 'ACTIVE', paymentType: 'SG_FAST_ACCOUNT', amount: sgd(5000), payeeLabel: '••••6789', frequency: 'MONTHLY', interval: 1, count: 6, nextOccurrence: 1, nextRun: '2027-01-13' };
  const asked: unknown[] = [];
  server.use(
    http.get('*/v1/payments/scheduled', () => HttpResponse.json({ data: [], hasNext: false })),
    http.get('*/v1/payments/standing-instructions', () => HttpResponse.json({ data: [plan] })),
    http.post('*/v1/payments/standing-instructions/*', async ({ request }) => {
      const text = await request.text();
      asked.push(text ? JSON.parse(text) : null);
      return HttpResponse.json({ ...plan, nextRun: undefined, ...answer });
    }),
  );
  open();
  await userEvent.click(await screen.findByRole('button', { name: /Every month/ }));
  for (const [i, name] of press.entries()) {
    if (i === press.length - 1) vi.setSystemTime(new Date('2027-01-12T17:00:00Z'));
    if (name.startsWith('{')) await userEvent.keyboard(name);
    else await userEvent.click(await screen.findByRole('button', { name: new RegExp(`^${name}`) }));
  }
  return asked;
};

it('a skip that comes too late says so, and names the payment the customer saw', async () => {
  const asked = await changeOn13({ nextOccurrence: 2, nextRun: '2027-02-15' }, ['Skip Wed, 13 Jan', 'Skip this payment']);
  expect(await screen.findByRole('status')).toHaveTextContent('The payment of Wed, 13 Jan had already started, so it was not skipped. The next payment is now Mon, 15 Feb.');
  expect(asked).toEqual([{ occurrence: 1 }]);
});

it.each([
  ['cancelled with the plan', { status: 'STOPPED', cancelledOccurrence: 1 }, false],
  ['already started', { status: 'STOPPED', nextOccurrence: 2 }, true],
])('stopping on the first day, first payment %s: says what the bank answered', async (_what, answer, going) => {
  await changeOn13(answer, ['Stop this plan', 'Stop payments']);
  await screen.findByRole('heading', { name: 'Your payments have stopped' });
  expect(!!screen.queryByText(/Today’s payment may already be on its way/)).toBe(going);
  expect(!!screen.queryByText('Not moved')).toBe(!going);
});

it('a new amount that misses a payment already started says from which day it counts', async () => {
  await changeOn13({ amount: sgd(500), nextOccurrence: 2, nextRun: '2027-02-15' }, ['Change the amount', '{Backspace}', 'Save']);
  expect(await screen.findByText(/Payments from Mon, 15 Feb on are/)).toBeInTheDocument();
});
