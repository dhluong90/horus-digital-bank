import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { DirectDebit } from '../../api/types';

const money = { amountMinor: 5000, currency: 'SGD' };
const base: DirectDebit = {
  mandateId: 'm1',
  status: 'ACTIVE',
  accountId: 'a1',
  billerId: 'b1',
  billerName: 'City Water',
  billerReference: '4821 0093 17',
  requestedLimit: money,
  perDebitLimit: money,
  requestedAt: '2026-12-01T00:00:00Z',
  requestExpiresAt: '2026-12-08T00:00:00Z',
  decidedAt: '2026-12-02T00:00:00Z',
  suspended: false,
  cancelling: false,
  recentDebits: [],
} as DirectDebit;

let rows: DirectDebit[] = [];
vi.mock('../../api/giroApi', () => ({
  useDirectDebits: () => ({ data: rows, isLoading: false, isError: false, refetch: vi.fn() }),
  useGiroAction: () => ({ mutate: vi.fn(), mutateAsync: vi.fn(), isPending: false }),
}));

import { DirectDebits } from './DirectDebits';

afterEach(cleanup);

describe('direct debit bill reference', () => {
  it('shows only the last four characters on the request screen', async () => {
    const { perDebitLimit: _omit, ...pending } = base;
    rows = [{ ...pending, status: 'PENDING_APPROVAL' }];
    render(<DirectDebits accounts={[]} onExit={() => {}} />);
    await userEvent.click(screen.getByRole('button', { name: /City Water/ }));
    expect(screen.getByText('••• 9317')).toBeInTheDocument();
    expect(screen.queryByText(/4821/)).toBeNull();
  });

  it('shows only the last four characters on the detail screen', async () => {
    rows = [base];
    render(<DirectDebits accounts={[]} onExit={() => {}} />);
    await userEvent.click(screen.getByRole('button', { name: /City Water/ }));
    expect(screen.getByText('••• 9317')).toBeInTheDocument();
    expect(screen.queryByText(/4821/)).toBeNull();
  });
});
