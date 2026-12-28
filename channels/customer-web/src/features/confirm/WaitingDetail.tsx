import { useEffect, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { fetchPayment } from '../../api/queries';
import { receiptKey, type Receipt } from '../../api/activityApi';
import { heldKey, useHeldPayments } from '../../api/heldApi';
import type { Account } from '../../api/types';
import { AppBar, Dock } from '../../components/Chrome';
import { NoticeView } from '../../components/NoticeView';
import { MoneyInline } from '../../components/Money';
import { t } from '../../i18n';
import { methodLabel } from '../activity/format';
import { LoadError } from '../activity/LoadError';
import { StatusHead } from '../activity/StatusHead';
import { Order } from '../overseas/Order';
import { routeOfType } from '../overseas/logic';
import { ConfirmItsYou, deliverToPayment } from '../stepup/ConfirmItsYou';
import { coverOf } from './cover';
import { limitText } from './Waiting';

/** The bank pushes every change; this only covers a stream that is down while the customer waits for an answer. */
const READ_AGAIN_MS = 15_000;
/** The bank takes a code within seconds. If the payment still waits after this, the code was not taken and is asked for again. */
const TAKEN_WITHIN_MS = 20_000;

type Step = 'details' | 'confirm' | 'confirmed' | 'phoneTooNew';

/**
 * The details of a payment that waits for the customer's code (PENDING_AUTH), however the customer came back to it. It uses the same
 * code step as the sending screens. Everything else it says follows the payment: when that is no longer waiting, because it was
 * confirmed here or on another device or ran out of time, the ordinary details take over.
 */
export function WaitingDetail({ receipt, accounts, onBack, onTrack, onDone, onAgain }: { receipt: Receipt; accounts: Account[]; onBack: () => void; onTrack: () => void; onDone: () => void; onAgain: () => void }) {
  const p = receipt.payment;
  const qc = useQueryClient();
  const [step, setStep] = useState<Step>('details');
  const [opensAt, setOpensAt] = useState('');
  const phoneTooNew = (at: string) => {
    setOpensAt(at);
    setStep('phoneTooNew');
  };
  const listed = useHeldPayments().data?.toConfirm.find((x) => x.paymentId === p.paymentId);
  // What to ask for is on the payment itself: the plain sheet, or the one that shows what the approval covers.
  const auth = useQuery({ queryKey: ['payment-auth', p.paymentId], retry: false, queryFn: async () => (await fetchPayment(p.paymentId)).payment });

  const readAgain = () => {
    void qc.invalidateQueries({ queryKey: receiptKey(p.paymentId) });
    void qc.invalidateQueries({ queryKey: heldKey });
  };
  // While an answer is awaited, and from the moment the list says that the time ran out.
  // Abroad the order's own screen follows the payment.
  const ownScreen = step === 'confirm' && routeOfType(p.paymentType) !== null;
  const following = !ownScreen && (step !== 'details' || listed?.timedOut === true);
  useEffect(() => {
    if (!following) return;
    if (listed?.timedOut) readAgain();
    const id = setInterval(readAgain, READ_AGAIN_MS);
    return () => clearInterval(id);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [following, listed?.timedOut, p.paymentId]);
  useEffect(() => {
    if (step !== 'confirmed') return;
    const id = setTimeout(() => setStep('details'), TAKEN_WITHIN_MS);
    return () => clearTimeout(id);
  }, [step]);

  const route = routeOfType(p.paymentType);
  const name = p.payeeName ?? (listed?.payeeName || undefined);

  if (step === 'confirm' && route && p.amount) {
    // Abroad the customer first sees the beneficiary as the bank holds it, and signs that.
    return <Order paymentId={p.paymentId} route={route} debit={p.amount} onNewRate={onAgain} onTrack={onTrack} onExit={() => setStep('details')} onPhoneTooNew={phoneTooNew} />;
  }
  // The account the money comes from, as the details below name it.
  const from = accounts.find((a) => a.accountId === receipt.fromAccountId);
  if (step === 'confirm') {
    return (
      <ConfirmItsYou
        action="PAYMENT_ORDER_SIGN"
        binding={{ paymentId: p.paymentId }}
        {...coverOf(auth.data, { to: name, signingTo: methodLabel(p), from: from ? `${from.name} ••• ${from.maskedNumber}` : undefined })}
        reading={auth.isFetching}
        reread={() => void auth.refetch()}
        {...(listed ? { by: limitText(listed.confirmBy) } : {})}
        doing="payment"
        onToken={async (token, key, left) => {
          await deliverToPayment(p.paymentId, token, key, left);
          setStep('confirmed');
          readAgain();
        }}
        onNotPending={() => {
          setStep('details');
          readAgain();
        }}
        onPhoneTooNew={phoneTooNew}
        onCancel={() => setStep('details')}
      />
    );
  }
  if (step === 'phoneTooNew') {
    // Nothing ended: the payment waits, and the phone it was started from can still confirm it.
    const other = listed ? t('phoneNew.other', { time: limitText(listed.confirmBy) }) : t('phoneNew.otherNoTime');
    const tooLate = opensAt !== '' && listed !== undefined && Date.parse(opensAt) > Date.parse(listed.confirmBy);
    return (
      <NoticeView
        tone="wait"
        title={t('phoneNew.title')}
        body={opensAt ? t('phoneNew.from', { time: limitText(opensAt) }) : other}
        detail={tooLate ? other : undefined}
        primary={{ label: t('common.done'), onClick: onDone }}
      />
    );
  }

  if (auth.isError && !auth.data) {
    return (
      <div className="view">
        <AppBar title={t('detail.title')} onBack={onBack} />
        <LoadError title={t('detail.error.title')} onRetry={() => void auth.refetch()} />
      </div>
    );
  }
  const confirmed = step === 'confirmed';
  const by = listed && !confirmed ? limitText(listed.confirmBy) : null;
  return (
    <div className="view">
      <AppBar title={t('detail.title')} onBack={onBack} />
      <div className="content">
        <StatusHead payment={confirmed ? { ...p, progress: { headline: t('waiting.confirmed'), detail: t('waiting.confirmed.line') } } : p} />
        <div className="amtcard">
          <div>
            <b>{name ?? methodLabel(p)}</b>
            {name ? <span>{methodLabel(p)}</span> : null}
          </div>
          {p.amount ? (
            // No minus: nothing has left the account.
            <span className="amtbig">
              <MoneyInline money={p.amount} />
            </span>
          ) : null}
        </div>
        {by || from ? (
          <dl className="panelcard facts-card">
            {by ? (
              <div className="kv">
                <dt>{t('waiting.confirmBy')}</dt>
                <dd>{by}</dd>
              </div>
            ) : null}
            {from ? (
              <div className="kv">
                <dt>{t('acct.rowFrom')}</dt>
                <dd>
                  {from.name} ••• {from.maskedNumber}
                </dd>
              </div>
            ) : null}
          </dl>
        ) : null}
        {confirmed ? null : <p className="act-sub" style={{ marginTop: 14 }}>{t('waiting.safe')}</p>}
      </div>
      <Dock>
        {confirmed ? null : (
          <button type="button" className="btn primary" disabled={!auth.data} onClick={() => setStep('confirm')}>
            {t('waiting.action')}
          </button>
        )}
        <button type="button" className={confirmed ? 'btn primary' : 'btn quiet'} onClick={onDone}>
          {t(confirmed ? 'common.done' : 'waiting.later')}
        </button>
      </Dock>
    </div>
  );
}
