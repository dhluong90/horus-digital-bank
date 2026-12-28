import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { ConfirmItsYou } from '../stepup/ConfirmItsYou';
import { coverOf, type Cover } from './cover';

const stepUp = vi.hoisted(() => ({ startStepUp: vi.fn(() => new Promise(() => undefined)) }));
vi.mock('../../api/payeesApi', async (orig) => ({ ...(await orig<typeof import('../../api/payeesApi')>()), startStepUp: stepUp.startStepUp }));

afterEach(() => {
  cleanup();
  stepUp.startStepUp.mockClear();
});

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
    expect(screen.getByText('New payee.')).toBeInTheDocument();
  });

  it('a large payment keeps its approval title and the same rows', () => {
    sheet({ signing: { amount: sgd(500000), to: 'Mei Lin', account: 'OCBC ••• 7890' } });
    expect(screen.getByText('Approve this payment')).toBeInTheDocument();
    const list = document.querySelector('dl.jrows') as HTMLElement;
    expect(list).toHaveTextContent('S$5,000.00');
    expect(list).toHaveTextContent('Mei Lin');
    expect(screen.queryByText('New payee.')).toBeNull();
  });

  it('a plan adds its first day and how it repeats', () => {
    sheet({ cover: { amount: sgd(2000), to: 'Mei Lin', firstDay: '3 Feb 2027', repeats: 'Every month' } });
    const list = document.querySelector('dl.jrows') as HTMLElement;
    expect(list).toHaveTextContent('First payment');
    expect(list).toHaveTextContent('3 Feb 2027');
    expect(list).toHaveTextContent('Repeats');
    expect(list).toHaveTextContent('Every month');
  });

  it('the account the money comes from is a row of its own, named From', () => {
    sheet({ cover: { amount: sgd(2000), to: 'Mei Lin', from: 'Everyday ••• 1234' } });
    const list = document.querySelector('dl.jrows') as HTMLElement;
    expect(list).toHaveTextContent('From');
    expect(list).toHaveTextContent('Everyday ••• 1234');
    expect(list).not.toHaveTextContent('Account');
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

describe('a payment sheet waits for what it is for', () => {
  const none = () => undefined;
  const waiting = (props: { cover?: Cover; reading?: boolean; reread?: () => void; by?: string }) =>
    render(<ConfirmItsYou action="PAYMENT_ORDER_SIGN" binding={{ paymentId: 'pmt_1' }} doing="payment" onToken={() => Promise.resolve()} onCancel={none} {...props} />);

  it('while the details are read: a calm line, no code field, no Confirm, and no step-up started', () => {
    waiting({ reading: true });
    expect(screen.getByRole('status')).toHaveTextContent('Getting the payment details');
    expect(screen.queryByLabelText('Code')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Confirm' })).toBeNull();
    expect(screen.getByRole('button', { name: 'Cancel' })).toBeInTheDocument();
    expect(stepUp.startStepUp).not.toHaveBeenCalled();
  });

  it('when they cannot be read: a short line, Try again, a way to leave, still no step-up', async () => {
    const reread = vi.fn();
    const left = vi.fn();
    render(<ConfirmItsYou action="PAYMENT_ORDER_SIGN" binding={{}} doing="payment" onToken={() => Promise.resolve()} onCancel={left} reread={reread} />);
    expect(screen.getByRole('alert')).toHaveTextContent('We could not read this payment');
    expect(screen.queryByLabelText('Code')).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Try again' }));
    expect(reread).toHaveBeenCalledTimes(1);
    await userEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(left).toHaveBeenCalledTimes(1);
    expect(stepUp.startStepUp).not.toHaveBeenCalled();
  });

  it('an amount without a payee is not enough', () => {
    waiting({ cover: { amount: sgd(2000) }, reread: none });
    expect(screen.getByRole('alert')).toBeInTheDocument();
    expect(stepUp.startStepUp).not.toHaveBeenCalled();
  });

  it('the time left to confirm stays on the page while the details are missing', () => {
    waiting({ reading: true, by: 'Tue 5 Jan, 5:00 pm' });
    expect(screen.getByText('Confirm by Tue 5 Jan, 5:00 pm')).toBeInTheDocument();
  });

  it('once amount and payee are known the step-up starts, and the rows show', () => {
    const view = waiting({ reading: true });
    view.rerender(<ConfirmItsYou action="PAYMENT_ORDER_SIGN" binding={{ paymentId: 'pmt_1' }} doing="payment" onToken={() => Promise.resolve()} onCancel={none} cover={{ amount: sgd(2000), to: 'Mei Lin' }} />);
    expect(stepUp.startStepUp).toHaveBeenCalledTimes(1);
    expect(document.querySelector('dl.jrows')).toHaveTextContent('Mei Lin');
  });

  it('a use that is no payment starts at once, as before', () => {
    render(<ConfirmItsYou action="LIMIT_RAISE" binding={{}} onToken={() => Promise.resolve()} onCancel={none} />);
    expect(stepUp.startStepUp).toHaveBeenCalledTimes(1);
  });
});
