import { afterAll, afterEach, beforeAll, beforeEach, expect, it } from 'vitest';
import { cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import type { Account, Payee } from '../../api/types';
import { PayProxy } from './PayProxy';

const sgd = (amountMinor: number) => ({ currency: 'SGD', amountMinor });
const accounts: Account[] = [{ accountId: 'a1', name: 'Everyday', maskedNumber: '0001', balance: sgd(500000), availableBalance: sgd(500000) }];
const saved = { payeeId: 'pye_2', name: 'Mei Lin', proxyType: 'NRIC', proxyValue: 'S1234567D', createdAt: '2026-12-01T00:00:00Z', newPayee: false } as unknown as Payee;

let checked: { method: string; value: string }[] = [];
let paid: Record<string, unknown>[] = [];
let reasonCode = '';
const server = setupServer(
  http.post('*/v1/payments/proxy-lookups', async ({ request }) => {
    checked.push((await request.json()) as { method: string; value: string });
    const at = (ms: number) => new Date(Date.now() + ms).toISOString();
    return HttpResponse.json({ lookupId: `pxl_${checked.length}`, method: 'PAYNOW_NRIC', proxyType: 'NRIC', proxyValueMasked: '****567D', payeeNameMasked: 'Mei L***', onUs: false, status: 'PENDING', expiresAt: at(900_000), createdAt: at(0) });
  }),
  http.post('*/v1/payments', async ({ request }) => {
    paid.push((await request.json()) as Record<string, unknown>);
    return HttpResponse.json({ paymentId: 'pmt_1', status: 'PENDING' }, { status: 202 });
  }),
  http.get('*/v1/payments/pmt_1', () => HttpResponse.json({ paymentId: 'pmt_1', status: 'REJECTED', type: 'PAYNOW_PROXY', reasonCode, reasonMessage: 'Raw words' })),
);
beforeAll(() => server.listen());
beforeEach(() => {
  checked = [];
  paid = [];
});
afterEach(() => {
  cleanup();
  server.resetHandlers();
});
afterAll(() => server.close());

const press = async (name: string | RegExp) => userEvent.click(await screen.findByRole('button', { name }));
const open = () =>
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <PayProxy mode="proxy" accounts={accounts} payee={saved} onExit={() => {}} />
    </QueryClientProvider>,
  );
const problem = (status: number, code: string) => HttpResponse.json({ status, code, title: 'Raw title' }, { status, headers: { 'Content-Type': 'application/problem+json' } });
/** Pays S$5 to the saved payee; the bank refuses it with this code. */
const refusedWith = async (code: string) => {
  reasonCode = code;
  open();
  await press('Continue');
  await press('5');
  await press('Review');
  await press(/^(Send|Pay) S\$5/);
};

const newPayee = 'New payee. We will ask you to confirm it is you.';

it('names the saved payee in the payment and says nothing about a new one once it was paid (#762)', async () => {
  await refusedWith('NAME_MISMATCH');
  await waitFor(() => expect(paid).toHaveLength(1));
  expect(paid[0]).toMatchObject({ type: 'PAYNOW_PROXY', payeeId: 'pye_2' });
  expect(screen.queryByText(newPayee)).toBeNull();
});

it('says at the review that a number that is not a saved payee will ask for the code (#762)', async () => {
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <PayProxy mode="proxy" accounts={accounts} onExit={() => {}} />
    </QueryClientProvider>,
  );
  await userEvent.type(await screen.findByRole('textbox'), '91234567');
  await press('Check the name');
  await press('Continue');
  await press('5');
  await press('Review');
  await screen.findByText(newPayee);
  await press(/^(Send|Pay) S\$5/);
  await waitFor(() => expect(paid).toHaveLength(1));
  expect(paid[0]).not.toHaveProperty('payeeId');
});

it('asks for another payee instead of checking the refused saved payee again (#682)', async () => {
  await refusedWith('PROXY_KIND_NOT_ALLOWED');
  await userEvent.click(await screen.findByRole('button', { name: 'Choose another payee' }, { timeout: 5000 }));

  await userEvent.click(await screen.findByRole('button', { name: 'Mobile' }));
  await userEvent.type(screen.getByRole('textbox'), '91234567');
  expect(checked).toHaveLength(1);
  await press('Check the name');
  await screen.findByTestId('lookup-name');
  expect(checked[1]).toEqual({ method: 'PAYNOW_MOBILE', value: '+6591234567' });
  await press('Back');
  expect(await screen.findByRole('textbox')).toHaveValue('9123 4567');
});

it('still checks the saved payee again when only the name check has to be repeated', async () => {
  await refusedWith('NAME_MISMATCH');
  await userEvent.click(await screen.findByRole('button', { name: /check the name again/i }, { timeout: 5000 }));
  await waitFor(() => expect(checked).toHaveLength(2));
  expect(checked[1]).toEqual(checked[0]);
});

it('lets the customer change the number of a saved payee whose name check failed (#682)', async () => {
  let tries = 0;
  server.use(
    http.post('*/v1/payments/proxy-lookups', () => {
      tries += 1;
      return problem(404, 'PROXY_NOT_FOUND');
    }),
  );
  open();
  await press('Change the number');
  expect(await screen.findByRole('textbox')).toHaveValue('');
  expect(tries).toBe(1);

  server.resetHandlers();
  await userEvent.type(screen.getByRole('textbox'), '91234567');
  await press('Check the name');
  await screen.findByTestId('lookup-name');
  expect(checked).toEqual([{ method: 'PAYNOW_MOBILE', value: '+6591234567' }]);
});

it('checks a saved payee again, and says so, when only its name check is no longer valid', async () => {
  server.use(http.post('*/v1/payments', () => problem(409, 'PROXY_LOOKUP_EXPIRED')));
  open();
  await press('Continue');
  await press('5');
  await press('Review');
  await press(/^(Send|Pay) S\$5/);
  await press('Check the name again');
  await screen.findByTestId('lookup-name');
  expect(checked).toHaveLength(2);
  expect(checked[1]).toEqual(checked[0]);
});
