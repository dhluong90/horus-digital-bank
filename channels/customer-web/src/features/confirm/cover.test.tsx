import { afterEach, describe, expect, it } from 'vitest';
import { cleanup, render, screen } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { ConfirmItsYou } from '../stepup/ConfirmItsYou';
import { coverOf, type Cover } from './cover';

afterEach(cleanup);

const sgd = (minor: number) => ({ currency: 'SGD', amountMinor: minor });
const nothing = () => undefined;

const sheet = (props: { signing?: Cover; cover?: Cover }) =>
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <ConfirmItsYou action="PAYMENT_ORDER_SIGN" binding={{ paymentId: 'pmt_1' }} doing="payment" onToken={() => Promise.resolve()} onCancel={nothing} {...props} />
    </QueryClientProvider>,
  );

describe('the code sheet shows what the code is for', () => {
  it('a small payment: the plain title and lead, with amount, payee and account, and a line for a new payee', () => {
    sheet({ cover: { amount: sgd(2000), to: 'Mei Lin', account: 'OCBC ••• 7890', first: true } });
    expect(screen.getByText('Confirm it’s you to continue.')).toBeInTheDocument();
    expect(screen.queryByText('Approve this payment')).toBeNull();
    const list = document.querySelector('dl.jrows') as HTMLElement;
    expect(list).toHaveTextContent('Amount');
    expect(list).toHaveTextContent('S$20.00');
    expect(list).toHaveTextContent('Mei Lin');
    expect(list).toHaveTextContent('OCBC ••• 7890');
    expect(screen.getByText('First payment to this person.')).toBeInTheDocument();
  });

  it('a large payment keeps its approval title and the same rows', () => {
    sheet({ signing: { amount: sgd(500000), to: 'Mei Lin', account: 'OCBC ••• 7890' } });
    expect(screen.getByText('Approve this payment')).toBeInTheDocument();
    const list = document.querySelector('dl.jrows') as HTMLElement;
    expect(list).toHaveTextContent('S$5,000.00');
    expect(list).toHaveTextContent('Mei Lin');
    expect(screen.queryByText('First payment to this person.')).toBeNull();
  });

  it('a plan adds its first day and how it repeats', () => {
    sheet({ cover: { amount: sgd(2000), to: 'Mei Lin', firstDay: '3 Feb 2027', repeats: 'Every month' } });
    const list = document.querySelector('dl.jrows') as HTMLElement;
    expect(list).toHaveTextContent('First payment');
    expect(list).toHaveTextContent('3 Feb 2027');
    expect(list).toHaveTextContent('Repeats');
    expect(list).toHaveTextContent('Every month');
  });

  it('a row with no value is left out, and without an amount there are no rows at all', () => {
    sheet({ cover: { amount: sgd(2000), to: '  ' } });
    const list = document.querySelector('dl.jrows') as HTMLElement;
    expect(list).toHaveTextContent('Amount');
    expect(list).not.toHaveTextContent('To');
    expect(list).not.toHaveTextContent('Account');
    cleanup();
    sheet({});
    expect(document.querySelector('dl.jrows')).toBeNull();
    expect(screen.getByText('Confirm it’s you to continue.')).toBeInTheDocument();
  });
});

describe('coverOf', () => {
  it('uses the status amount, and keeps the kind of approval the bank asked for', () => {
    expect(coverOf({ amount: sgd(2000), authentication: { kind: 'STEP_UP' } }, { to: 'Mei Lin' })).toEqual({ cover: { amount: sgd(2000), to: 'Mei Lin' } });
    expect(coverOf({ amount: sgd(500000), authentication: { kind: 'SIGNING' } }, { to: 'Mei Lin', first: true })).toEqual({ signing: { amount: sgd(500000), to: 'Mei Lin', first: true } });
  });
  it('invents nothing: no status or no amount gives no rows, and a missing payee is not replaced for a small payment', () => {
    expect(coverOf(undefined, { to: 'Mei Lin' })).toEqual({});
    expect(coverOf(null, { to: 'Mei Lin' })).toEqual({});
    expect(coverOf({ authentication: { kind: 'STEP_UP' } }, { to: 'Mei Lin' })).toEqual({});
    expect(coverOf({ amount: sgd(2000) }, { to: '', signingTo: 'PayNow' })).toEqual({ cover: { amount: sgd(2000) } });
    expect(coverOf({ amount: sgd(500000), authentication: { kind: 'SIGNING' } }, { signingTo: 'PayNow' })).toEqual({ signing: { amount: sgd(500000), to: 'PayNow' } });
  });
});
