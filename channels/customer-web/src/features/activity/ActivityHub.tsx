import { useEffect, useState } from 'react';
import type { Account, HeldPayment } from '../../api/types';
import type { ToConfirm } from '../../api/toConfirm';
import type { Again } from '../confirm/again';
import type { Alert } from '../../api/activityApi';
import { AbroadTracking } from './AbroadDetail';
import { ActivityList, type Opened } from './ActivityList';
import { AlertMoney, AlertsView, EntryView, type AlertScreen } from './EntryAndAlerts';
import { PaymentDetail } from './PaymentDetail';
import { AskBack, RecallCaseView, RecallSent } from './Recall';
import { ReceiptView } from './Receipt';
import './activity.css';

type Screen =
  | { k: 'root' }
  | { k: 'payment'; paymentId: string }
  | { k: 'tracking'; paymentId: string }
  | { k: 'receipt'; paymentId: string }
  | { k: 'ask'; paymentId: string }
  | { k: 'sent'; paymentId: string }
  | { k: 'case'; paymentId: string }
  | { k: 'entry'; accountId: string; reference: string }
  | { k: 'alert'; alert: Alert };

interface Props {
  /** `activity` is the Activity tab; `alerts` is the list the bell opens. */
  root: 'activity' | 'alerts';
  accounts: Account[];
  held?: HeldPayment[];
  heldLoading?: boolean;
  toConfirm?: ToConfirm[];
  waitingStale?: boolean;
  /** A payment to open at once, on top of the list. */
  startAt?: string | null;
  onAgain?: (again: Again) => void;
  /** Leaving the root of `alerts` (back or Done) closes it. */
  onExit?: () => void;
  /** An alert about a plan, a limit, a Money Lock or a direct debit request opens that screen. */
  onOpenScreen?: (screen: AlertScreen) => void;
  /** True while a screen above the root is open, so the app can hide its tab bar. */
  onSubview?: (open: boolean) => void;
}

/** The M4 customer screens: activity, alerts, one payment, its receipt, and asking for it back. One screen at a time, back goes one step. */
export function ActivityHub({ root, accounts, held = [], heldLoading = false, toConfirm = [], waitingStale = false, startAt = null, onAgain, onExit, onOpenScreen, onSubview }: Props) {
  const [stack, setStack] = useState<Screen[]>(startAt ? [{ k: 'payment', paymentId: startAt }] : []);
  const top: Screen = stack[stack.length - 1] ?? { k: 'root' };
  useEffect(() => {
    onSubview?.(stack.length > 0);
  }, [stack.length, onSubview]);
  useEffect(() => () => onSubview?.(false), [onSubview]);

  const push = (s: Screen) => setStack((st) => [...st, s]);
  const pop = () => setStack((st) => st.slice(0, -1));
  const toRoot = () => (root === 'alerts' && onExit ? onExit() : setStack([]));
  const open = (o: Opened) => push(o.kind === 'payment' ? { k: 'payment', paymentId: o.paymentId } : { k: 'entry', accountId: o.accountId, reference: o.reference });

  switch (top.k) {
    case 'payment':
      return <PaymentDetail paymentId={top.paymentId} accounts={accounts} onBack={pop} onTrack={() => push({ k: 'tracking', paymentId: top.paymentId })} onReceipt={() => push({ k: 'receipt', paymentId: top.paymentId })} onAsk={() => push({ k: 'ask', paymentId: top.paymentId })} onCase={() => push({ k: 'case', paymentId: top.paymentId })} onDone={toRoot} onAgain={onAgain} />;
    case 'tracking':
      return <AbroadTracking paymentId={top.paymentId} onBack={pop} onDone={toRoot} />;
    case 'receipt':
      return <ReceiptView paymentId={top.paymentId} accounts={accounts} onBack={pop} onDone={toRoot} />;
    case 'ask':
      return <AskBack paymentId={top.paymentId} onBack={pop} onSent={() => setStack((st) => [...st.slice(0, -1), { k: 'sent', paymentId: top.paymentId }])} onExisting={() => setStack((st) => [...st.slice(0, -1), { k: 'case', paymentId: top.paymentId }])} />;
    case 'sent':
      return <RecallSent onSee={() => setStack((st) => [...st.slice(0, -1), { k: 'case', paymentId: top.paymentId }])} onDone={toRoot} />;
    case 'case':
      return <RecallCaseView paymentId={top.paymentId} known={undefined} onBack={pop} onPayment={() => (stack.length > 1 && stack[stack.length - 2]?.k === 'payment' ? pop() : push({ k: 'payment', paymentId: top.paymentId }))} onDone={toRoot} />;
    case 'entry':
      return <EntryView accountId={top.accountId} reference={top.reference} accounts={accounts} onBack={pop} onDone={toRoot} />;
    case 'alert':
      return <AlertMoney alert={top.alert} accounts={accounts} onBack={pop} onDone={toRoot} />;
    default:
      return root === 'alerts' ? (
        <AlertsView onBack={() => onExit?.()} onOpenPayment={(paymentId) => push({ k: 'payment', paymentId })} onOpenAlert={(alert) => push({ k: 'alert', alert })} onOpenScreen={(s) => onOpenScreen?.(s)} />
      ) : (
        <ActivityList accounts={accounts} held={held} heldLoading={heldLoading} toConfirm={toConfirm} waitingStale={waitingStale} onOpen={open} />
      );
  }
}
