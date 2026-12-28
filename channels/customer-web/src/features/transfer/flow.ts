import type { Again } from '../confirm/again';
import type { Account, DailyLimit } from '../../api/types';
import { parseAmountInput, pressKey, toAmountInput, type Money } from '../../money';
import type { Rejection } from '../refusal/refusal';

export type { Rejection };

export type Screen = 'accounts' | 'pick-from' | 'pick-to' | 'amount' | 'review' | 'sending' | 'receipt' | 'rejected';

export interface FlowState {
  screen: Screen;
  fromId: string;
  toId: string;
  text: string;
  /** One key per user intent. It survives a retry of the same intent and is dropped when the intent changes. */
  intentKey: string | null;
  paymentId: string | null;
  rejection: Rejection | null;
}


export type Action =
  | { type: 'goto'; screen: Screen }
  | { type: 'choose'; leg: 'from' | 'to'; accountId: string }
  | { type: 'swap' }
  | { type: 'key'; key: string; currency: string }
  | { type: 'intent'; key: string }
  | { type: 'accepted'; paymentId: string }
  | { type: 'rejected'; code: string | null; message: string | null; limit?: DailyLimit | null }
  | { type: 'retry' }
  /** Start the amount step again with a known amount, as a new intent. */
  | { type: 'prefill'; text: string };

export function initialFlow({ accounts, again }: { accounts: ReadonlyArray<Account>; again?: Again | null | undefined }): FlowState {
  const known = (id: string | undefined) => accounts.find((a) => a.accountId === id)?.accountId;
  const from = known(again?.fromAccountId);
  const to = known(again?.toAccountId);
  return {
    screen: 'accounts',
    // Both or neither, so the two can never be the same account.
    fromId: (from && to ? from : accounts[0]?.accountId) ?? '',
    toId: (from && to ? to : accounts[1]?.accountId) ?? '',
    text: again?.amount ? toAmountInput(again.amount) : '',
    intentKey: null,
    paymentId: null,
    rejection: null,
  };
}

export function flowReducer(state: FlowState, action: Action): FlowState {
  switch (action.type) {
    case 'goto':
      return { ...state, screen: action.screen };
    case 'choose': {
      const next = action.leg === 'from' ? { fromId: action.accountId } : { toId: action.accountId };
      const merged = { ...state, ...next, intentKey: null, screen: 'accounts' as const };
      // Picking the account already used on the other leg swaps the two, so the pair is never the same account.
      if (merged.fromId === merged.toId) {
        return action.leg === 'from' ? { ...merged, toId: state.fromId } : { ...merged, fromId: state.toId };
      }
      return merged;
    }
    case 'swap':
      return { ...state, fromId: state.toId, toId: state.fromId, intentKey: null };
    case 'key':
      return { ...state, text: pressKey(state.text, action.key, action.currency), intentKey: null };
    case 'intent':
      return { ...state, intentKey: state.intentKey ?? action.key };
    case 'accepted':
      return { ...state, paymentId: action.paymentId, screen: 'sending' };
    case 'rejected':
      return { ...state, rejection: { code: action.code, message: action.message, limit: action.limit ?? null }, screen: 'rejected' };
    case 'retry':
      return { ...state, screen: 'amount', paymentId: null, rejection: null, intentKey: null };
    case 'prefill':
      return { ...state, text: action.text, screen: 'amount', paymentId: null, rejection: null, intentKey: null };
  }
}

export function amountOf(state: FlowState, currency: string): Money | null {
  const minor = parseAmountInput(state.text, currency);
  return minor === null ? null : { currency, amountMinor: minor };
}
