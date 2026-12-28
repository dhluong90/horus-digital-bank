import { StaleNote } from '../../components/StaleNote';
import { useEffect, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { fetchPayment, useRefreshBalances } from '../../api/queries';
import { usePaymentOutcome } from '../../api/usePaymentOutcome';
import { duplicateOf, holdOf } from '../../api/types';
import { DuplicateWarning } from '../duplicate/DuplicateWarning';
import { HoldView } from '../hold/HoldView';
import { useReceipt } from '../../api/activityApi';
import { useOverseasPayment, useTracking, type OverseasCreditorView } from '../../api/overseasApi';
import { Dock } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { MoneyDisplay } from '../../components/Money';
import { NoticeView } from '../../components/NoticeView';
import { t } from '../../i18n';
import type { Money } from '../../money';
import { usePaymentPush } from '../activity/usePaymentPush';
import { ConfirmItsYou, deliverToPayment } from '../stepup/ConfirmItsYou';
import { ConfirmBeneficiary } from './Confirm';
import { isOverseas, whereItIs, type RouteKind } from './logic';

interface Props {
  paymentId: string;
  route: RouteKind;
  debit: Money;
  /** Found by the check of an order whose answer was lost. */
  afterCheck?: boolean;
  /** The quote is still known, so a new rate can be asked for; otherwise the customer starts again. */
  canRequote?: boolean;
  onNewRate: () => void;
  onTrack: (masked: string, gets: Money | null) => void;
  onExit: () => void;
  /** This phone was set up too recently to confirm it; it keeps waiting. */
  onPhoneTooNew?: (opensAt: string) => void;
}

/** One order after it was placed: show the masked beneficiary, sign what was shown, then say where the money is. */
export function Order({ paymentId, route, debit, afterCheck = false, canRequote = true, onNewRate, onTrack, onExit, onPhoneTooNew }: Props) {
  const { status } = usePaymentOutcome(paymentId, false);
  const refresh = useRefreshBalances();
  const state = status?.status;
  // The masked view comes from the read of the payment; a pushed update does not carry it.
  const read = useQuery({
    queryKey: ['overseas', 'order', paymentId],
    enabled: state === 'PENDING_AUTH',
    gcTime: 0,
    staleTime: 0,
    queryFn: async () => (await fetchPayment(paymentId)).payment,
  });
  const view: OverseasCreditorView | undefined = isOverseas(read.data) ? read.data?.creditor : undefined;
  const [signing, setSigning] = useState<{ caseVersion: string } | null>(null);
  const [changed, setChanged] = useState(false);
  // The customer gave a code. `leftAt`: when the payment was seen to be anything but "waiting for the code" afterwards. Only then can a
  // new "waiting" be a new question; before it, it is the old status that is still being read.
  const [confirmed, setConfirmed] = useState(false);
  const [leftAt, setLeftAt] = useState<number | null>(null);
  const [dupAnswered, setDupAnswered] = useState(false);
  const [maskedName, setMaskedName] = useState('');
  const [gets, setGets] = useState<Money | null>(null);

  useEffect(() => {
    if (state === 'COMPLETED') void refresh();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [state]);

  useEffect(() => {
    if (confirmed && leftAt === null && state && state !== 'PENDING_AUTH') setLeftAt(Date.now());
  }, [confirmed, leftAt, state]);
  // The bank asks again after a code: what it asks about is read again first, and the old answer is dropped once that is in.
  const again = confirmed && leftAt !== null && state === 'PENDING_AUTH';
  const readNew = again && read.dataUpdatedAt > leftAt && !read.isFetching;
  useEffect(() => {
    if (again) void read.refetch();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [again]);
  // The sheet belongs to the question it was opened for: once the payment is anything but "waiting for the code", it is gone.
  useEffect(() => {
    if (state && state !== 'PENDING_AUTH') setSigning(null);
  }, [state]);
  useEffect(() => {
    if (!readNew) return;
    setConfirmed(false);
    setLeftAt(null);
    setSigning(null);
    setChanged(false);
  }, [readNew]);

  // A repeat of the customer's own earlier payment: the payment waits for one answer, before any code. The name is on the read.
  const earlier = state === 'PENDING' && !dupAnswered ? duplicateOf(status) : null;
  const who = useQuery({
    queryKey: ['overseas', 'order-repeat', paymentId],
    enabled: earlier !== null,
    gcTime: 0,
    queryFn: async () => (await fetchPayment(paymentId)).payment,
  });

  if (state === 'REJECTED') return <NotSent line={status?.reasonMessage ?? t('os.rejected.default')} canRequote={canRequote} onNewRate={onNewRate} onExit={onExit} />;

  if (state === 'PENDING_AUTH' && (!confirmed || again)) {
    // While the code sheet is open, no background read (app back in front, poll, failed read) replaces it; only a 409 CASE_CHANGED,
    // a read with a new caseVersion, or the end of the question does.
    const keep = signing !== null && !confirmed && view !== undefined;
    if (!keep && read.isError && !read.isFetching) {
      return <NoRead onRetry={() => void read.refetch()} onExit={onExit} />;
    }
    if (!keep && (!view || read.isFetching || (again && !readNew))) {
      return <Getting />;
    }
    if (!view) return <Getting />;
    // After a code the old sheet is never shown again, not even for the one render before it is dropped: it would start a step-up.
    // The same payment with a new caseVersion: the sheet is not shown, not even for this render; the page asks again with the notice.
    const stale = signing !== null && view.caseVersion !== signing.caseVersion;
    if (stale && !confirmed) {
      setSigning(null);
      setChanged(true);
    }
    if (signing && !stale && !confirmed) {
      return (
        <ConfirmItsYou
          action="PAYMENT_ORDER_SIGN"
          binding={{ paymentId, caseVersion: signing.caseVersion }}
          signing={{ amount: debit, to: view.nameMasked ?? '', ...(view.accountMasked ? { account: view.accountMasked } : {}) }}
          doing="payment"
          reading={read.isFetching}
          reread={() => void read.refetch()}
          onToken={async (token, key, left) => {
            await deliverToPayment(paymentId, token, key, left);
            setConfirmed(true);
          }}
          onCaseChanged={() => {
            // What was shown is no longer what is held: read it again and ask again.
            setSigning(null);
            setChanged(true);
            void read.refetch();
          }}
          // Confirmed elsewhere, or over: the payment itself says which, a moment later.
          onNotPending={() => setConfirmed(true)}
          {...(onPhoneTooNew ? { onPhoneTooNew } : {})}
          onCancel={() => setSigning(null)}
        />
      );
    }
    return (
      <ConfirmBeneficiary
        view={view}
        debit={debit}
        changed={changed}
        afterCheck={afterCheck}
        onConfirm={() => {
          setMaskedName(view.nameMasked ?? '');
          setGets(view.creditAmount ?? null);
          setSigning({ caseVersion: view.caseVersion });
        }}
        onCancel={onExit}
      />
    );
  }

  // Held for a check: the status stays PENDING and carries the hold, as for a payment at home. The words are the same, and nothing says why.
  const hold = state === 'PENDING' ? holdOf(status) : null;
  if (hold) return <HoldView hold={hold} onDone={onExit} />;

  if (earlier) {
    const name = (isOverseas(status) ? status?.creditor?.nameMasked : undefined) ?? who.data?.creditor?.nameMasked;
    if (!name && who.isPending) return <Getting />;
    return <DuplicateWarning paymentId={paymentId} earlier={earlier} amount={debit} name={name ?? t('os.dup.payee')} onAnswered={() => setDupAnswered(true)} />;
  }

  if (state === 'COMPLETED') return <Result paymentId={paymentId} route={route} debit={debit} name={maskedName} gets={gets} foundSent={afterCheck && !confirmed} canRequote={canRequote} onNewRate={onNewRate} onTrack={onTrack} onExit={onExit} />;

  return <SendingView onExit={onExit} />;
}

const NoRead = ({ onRetry, onExit }: { onRetry: () => void; onExit: () => void }) => (
  <NoticeView title={t('os.error.title')} body={t('os.confirm.noread')} tone="wait" icon="info" primary={{ label: t('common.retry'), onClick: onRetry }} secondary={{ label: t('reject.close'), onClick: onExit }} />
);

const Getting = () => (
  <div className="view">
    <div className="proc" role="status" aria-live="polite">
      <h2>{t('os.confirm.loading')}</h2>
    </div>
  </div>
);

/** After this long on "Sending" the customer is told it is slow and may leave: the result then waits in Activity. */
export const SLOW_MS = 10_000;

const SendingView = ({ onExit }: { onExit: () => void }) => {
  const [slow, setSlow] = useState(false);
  useEffect(() => {
    const id = setTimeout(() => setSlow(true), SLOW_MS);
    return () => clearTimeout(id);
  }, []);
  return (
    <div className="view">
      <div className="proc" role="status" aria-live="polite">
        <div className="caps accent">{t('transfer.sendingKicker')}</div>
        <h2>{t('os.sending')}</h2>
        {slow ? <p className="slow">{t('os.slow')}</p> : null}
      </div>
      {slow ? (
        <Dock>
          <button type="button" className="btn primary" onClick={onExit}>
            {t('os.slow.leave')}
          </button>
        </Dock>
      ) : null}
    </div>
  );
};

/**
 * What became of an order the bank took. It stays open, and opens again with Back from the tracking, while the money is still on its
 * way: so it reads the payment as the details and the tracking do, and says "Arrived" only when they would.
 */
function Result({ paymentId, route, debit, name: nameShown, gets: getsShown, foundSent, canRequote = true, onNewRate, onTrack, onExit }: Props & { name: string; gets: Money | null; foundSent: boolean }) {
  const order = useOverseasPayment(paymentId);
  const receipt = useReceipt(paymentId);
  const tracking = useTracking(paymentId);
  usePaymentPush(paymentId, true);
  // Both are known here only right after the confirmation. Later the payment itself does.
  const name = nameShown || (order.data?.creditor?.nameMasked ?? '');
  const gets = getsShown ?? order.data?.creditor?.creditAmount ?? null;
  const where = whereItIs({ route, tracking: tracking.data, payment: order.data, receipt: receipt.data?.payment, gets, name });

  if (where?.state === 'NOT_SENT') return <NotSent line={where.line} canRequote={canRequote} onNewRate={onNewRate} onExit={onExit} />;
  // The instant route may have arrived already: say nothing until that is known. A bank transfer takes days either way.
  if (!where && route === 'PAYNOW_XB' && tracking.isPending && tracking.failureCount === 0) return <SendingView onExit={onExit} />;

  const moving = !where || where.state === 'MOVING';
  const justSent = moving && !where?.note && route === 'SWIFT';
  const title = justSent ? t(foundSent ? 'os.sent.found' : 'os.sent.title') : (where?.title ?? t('os.track.onWay'));
  const line = justSent ? t(foundSent ? 'os.sent.found.line' : 'os.sent.line') : (where?.line ?? t('os.sent.line'));
  // What they get is said only while they can get it, as on the tracking.
  const amount = where?.state === 'RETURNED' ? debit : gets;
  return (
    <div className="view">
      <div className="content">
        <StaleNote of={[order, receipt, tracking]} />
        <div className="oc" role="status">
          <div className="terminus">
            <Icon name={moving ? 'plane' : 'check'} />
          </div>
          <div className="caps accent">{title}</div>
          {amount ? <MoneyDisplay money={amount} className="amt disp" /> : null}
          {line ? <div className="to">{line}</div> : null}
          {where?.note ? (
            <div className="to">
              <b>{where.note}</b>
            </div>
          ) : null}
        </div>
      </div>
      <Dock>
        <button type="button" className="btn primary" onClick={() => onTrack(name, gets)}>
          {t('os.sent.track')}
        </button>
        <button type="button" className="btn quiet" onClick={onExit}>
          {t('receipt.done')}
        </button>
      </Dock>
    </div>
  );
}

/** Refused, by the bank or later by the network. The words are the bank's own, as given. */
export const NotSent = ({ line, canRequote, onNewRate, onExit }: { line: string; canRequote: boolean; onNewRate: () => void; onExit: () => void }) => (
  <NoticeView
    title={t('os.rejected.title')}
    body={line}
    tone="wait"
    icon="info"
    primary={{ label: t(canRequote ? 'os.rejected.again' : 'os.rejected.restart'), onClick: onNewRate }}
    secondary={{ label: t('reject.close'), onClick: onExit }}
  />
);
