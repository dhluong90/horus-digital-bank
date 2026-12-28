import { useRef, useState } from 'react';
import { answerIsSettled, useAnswerDuplicate } from '../../api/duplicateApi';
import type { EarlierPayment } from '../../api/types';
import { AppBar, Dock } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { MoneyInline } from '../../components/Money';
import { agoLine } from '../../clock';
import { t } from '../../i18n';
import type { Money } from '../../money';
import { FailureLine } from '../payacct/FailureLine';
import { useAttempt } from '../payacct/useAttempt';

const initials = (name: string) => name.split(/\s+/).filter(Boolean).slice(0, 2).map((w) => w.charAt(0).toUpperCase()).join('');

/** D-099: first word in full, every other word its first letter and "***". A name the server already masked is left as it is. */
export function maskedName(name: string): string {
  if (name.includes('*')) return name;
  const [first, ...rest] = name.trim().split(/\s+/);
  return [first, ...rest.map((w) => `${w.charAt(0)}***`)].join(' ');
}

function PaymentRow({ name, amount, when }: { name: string; amount: Money; when: string }) {
  return (
    <div className="row dupcard">
      <span className="ic-arch" aria-hidden="true">
        {initials(name)}
      </span>
      <span className="m">
        <span className="t">{name}</span>
        <span className="s">{when}</span>
      </span>
      <span className="v">
        <MoneyInline money={amount} />
      </span>
    </div>
  );
}

/**
 * "This looks like a payment you just made" (screens 20 and 21). Shows only the payee (a biller in full, others masked), the amount and the time of each
 * payment. The safe action comes first. The customer answers once; the payment's own status says what happens next.
 * `onAnswered` is called when the server took the answer, or says the payment is no longer waiting (409 or 404).
 */
export function DuplicateWarning(props: { paymentId: string; earlier: EarlierPayment; amount: Money; name: string; biller?: boolean | undefined; onAnswered: () => void }) {
  const { paymentId, earlier, amount } = props;
  // A biller is a company of the bank's list, so it reads in full, as the earlier payment does. Everyone else is masked.
  const name = props.biller ? props.name : maskedName(props.name);
  const answer = useAnswerDuplicate();
  const [confirming, setConfirming] = useState(false);
  const attempt = useAttempt('answer');
  // One key per choice, reused on a retry so the same answer never posts twice.
  const keys = useRef({ yes: crypto.randomUUID(), no: crypto.randomUUID() });

  const send = (confirmed: boolean) => {
    attempt.clear();
    answer.mutate(
      { paymentId, confirmed, idempotencyKey: confirmed ? keys.current.yes : keys.current.no },
      {
        onSuccess: props.onAnswered,
        // Already answered or timed out: the payment's status is the truth, so follow it.
        onError: (e) => (answerIsSettled(e) ? props.onAnswered() : attempt.fail(e, t('dup.error'))),
      },
    );
  };

  return (
    <div className="view">
      <AppBar title={t('dup.bar')} />
      <div className="content dup">
        <div className="dup-head">
          <span className="dup-mark" aria-hidden="true">
            <Icon name="info" />
          </span>
          <div>
            <h2>{t('dup.title')}</h2>
            <p>{t('dup.sub')}</p>
          </div>
        </div>
        <div className="caps dup-k">{t('dup.earlier')}</div>
        <PaymentRow name={earlier.payeeNameMasked} amount={earlier.amount} when={agoLine(earlier.createdAt)} />
        <div className="caps dup-k">{t('dup.this')}</div>
        <PaymentRow name={name} amount={amount} when={t('dup.now')} />
        <FailureLine notice={attempt.notice} />
      </div>
      {confirming ? (
        <div className="dupsheet" role="dialog" aria-modal="true" aria-labelledby="dup-confirm-h">
          <span className="grab" aria-hidden="true" />
          <h2 id="dup-confirm-h">
            {t('dup.confirm.before')}
            <MoneyInline money={amount} />
            {t('dup.confirm.after')}
          </h2>
          <p>{t('dup.confirm.body', { name })}</p>
          <button type="button" className="btn primary" disabled={answer.isPending || attempt.waiting} onClick={() => send(true)}>
            {t('dup.confirm.yes')}
          </button>
          <button type="button" className="btn quiet" disabled={answer.isPending} onClick={() => setConfirming(false)}>
            {t('dup.confirm.cancel')}
          </button>
        </div>
      ) : (
        <Dock>
          <button type="button" className="btn primary" disabled={answer.isPending || attempt.waiting} onClick={() => send(false)}>
            {t('dup.dont')}
          </button>
          <button type="button" className="btn outline" disabled={answer.isPending} onClick={() => setConfirming(true)}>
            {t('dup.send')}
          </button>
        </Dock>
      )}
    </div>
  );
}
