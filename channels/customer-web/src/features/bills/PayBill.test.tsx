import { QueryClientProvider } from '@tanstack/react-query';
import { act, cleanup, render, screen } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import { afterAll, afterEach, beforeAll, expect, it } from 'vitest';
import { billKeys } from '../../api/billsApi';
import { createQueryClient } from '../../api/queryClient';
import type { Account } from '../../api/types';
import { PayBill } from './PayBill';

const server = setupServer(http.get('*/v1/payments/billers', () => HttpResponse.json({ status: 429 }, { status: 429, headers: { 'Content-Type': 'application/problem+json', 'Retry-After': '30' } })));
beforeAll(() => server.listen());
afterEach(cleanup);
afterAll(() => server.close());

it('keeps the billers on the screen when a refresh fails (#721)', async () => {
  const qc = createQueryClient();
  qc.setQueryData(billKeys.billers, [{ billerCode: 'CITY', billerName: 'City Power', kind: 'BILLER', referenceRegex: '^[0-9]{8}$' }]);
  const none = () => undefined;
  render(
    <QueryClientProvider client={qc}>
      <PayBill accounts={[{ accountId: 'a1', name: 'Savings', maskedNumber: '1234', balance: { currency: 'SGD', amountMinor: 100 } } as Account]} onExit={none} onUpcoming={none} />
    </QueryClientProvider>,
  );
  await act(() => qc.invalidateQueries({ queryKey: billKeys.billers }));
  expect(qc.getQueryState(billKeys.billers)?.status).toBe('error');
  // The screen hears of it a moment later.
  await act(() => new Promise((r) => setTimeout(r, 50)));
  expect(screen.getByRole('button', { name: /City Power/ })).toBeInTheDocument();
});
