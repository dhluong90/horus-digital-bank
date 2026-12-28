import { useEffect, useRef } from 'react';
import { ApiError } from '../../api/client';
import { fetchActivity } from '../../api/activityApi';
import { fetchPayment, useCreatePayment } from '../../api/queries';
import type { PaymentRequest, PaymentStatus } from '../../api/types';
import { NoticeView } from '../../components/NoticeView';
import { t } from '../../i18n';
import type { Money } from '../../money';
import { retryAfterOf } from '../payacct/problems';
import type { Unanswered } from './unanswered';

/** The order as it was sent. Known only until the app is closed, because it names who is paid. */
export interface SentOrder {
  idempotencyKey: string;
  body: PaymentRequest;
}

const WAITS_MS = [2000, 3000, 5000, 10_000] as const;
/** A payment can move from "in progress" to the entries between the two reads of one look, so one empty look is not proof. */
const EMPTY_LOOKS = 2;

interface Props {
  open: Unanswered;
  sent: SentOrder | null;
  onFound: (paymentId: string, debit: Money) => void;
  onNothingSent: () => void;
  onExit: () => void;
}

/**
 * Finds out what became of an order whose answer was lost: it repeats the same order under the same key, and looks for a payment at our
 * rate in the list. Until it knows, the customer can only close it. "Not sent" is said only after the rate has run out.
 */
export function Checking({ open, sent, onFound, onNothingSent, onExit }: Props) {
  const create = useCreatePayment();
  const latest = useRef({ create: create.mutateAsync, onFound, onNothingSent });
  latest.current = { create: create.mutateAsync, onFound, onNothingSent };

  useEffect(() => {
    let stopped = false;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const notOurs = new Set<string>();
    let empty = 0;

    const round = async (n: number) => {
      const over = Date.now() >= open.overAt;
      let wait: number = WAITS_MS[Math.min(n, WAITS_MS.length - 1)] ?? 10_000;
      const failed = (e: unknown) => {
        wait = Math.max(wait, (retryAfterOf(e) ?? 0) * 1000);
      };
      if (sent) {
        try {
          const { paymentId } = await latest.current.create(sent);
          if (!stopped) latest.current.onFound(paymentId, sent.body.amount);
          return;
        } catch (e) {
          // Even a refusal proves nothing about the first try, which may still be on its way: the list and the rate decide.
          failed(e);
        }
      }
      if (stopped) return;
      try {
        const found = await look(open, notOurs);
        if (stopped) return;
        if (found) return latest.current.onFound(found.paymentId, found.amount);
        empty = over ? empty + 1 : 0;
        if (empty >= EMPTY_LOOKS) return latest.current.onNothingSent();
      } catch (e) {
        empty = 0;
        failed(e);
      }
      if (!stopped) timer = setTimeout(() => void round(n + 1), wait);
    };
    // Straight after a lost answer the line is given a moment; an order found on opening is looked up at once.
    timer = setTimeout(() => void round(sent ? 1 : 0), sent ? WAITS_MS[0] : 0);
    return () => {
      stopped = true;
      clearTimeout(timer);
    };
  }, [open, sent]);

  return <NoticeView title={t('os.checking.title')} body={t('os.checking.body')} detail={t('os.checking.once')} tone="wait" primary={{ label: t('reject.close'), onClick: onExit }} />;
}

/** Null for a listed payment that was not ordered in the app: ours always was. Any other failure means that we do not know. */
async function readOwn(paymentId: string): Promise<PaymentStatus | null> {
  try {
    return (await fetchPayment(paymentId)).payment;
  } catch (e) {
    if (e instanceof ApiError && e.problem.status === 404) return null;
    throw e;
  }
}

/** The payment made at our rate, or null when the list was read in full back to the quote and has none. Throws when that is not known. */
async function look(open: Unanswered, notOurs: Set<string>): Promise<{ paymentId: string; amount: Money } | null> {
  const since = Date.parse(open.since);
  let cursor: string | null = null;
  for (;;) {
    const page = await fetchActivity(open.accountId, cursor);
    for (const p of [...page.inProgress, ...page.entries.flatMap((e) => (e.payment ? [e.payment] : []))]) {
      if (notOurs.has(p.paymentId) || (p.createdAt && Date.parse(p.createdAt) < since)) continue;
      const payment = await readOwn(p.paymentId);
      if (!payment) continue;
      if (payment.creditor?.quoteId === open.quoteId) return { paymentId: payment.paymentId, amount: payment.amount };
      notOurs.add(p.paymentId);
    }
    const last = page.entries.at(-1)?.postedAt;
    if (!page.nextCursor || (last && Date.parse(last) < since)) return null;
    cursor = page.nextCursor;
  }
}
