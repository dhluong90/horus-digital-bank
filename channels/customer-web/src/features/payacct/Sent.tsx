import { useRef, useState } from 'react';
import { ApiError } from '../../api/client';
import { useAddPayee, type AddPayeeInput } from '../../api/payeesApi';
import { Dock, JourneyView } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { MoneyDisplay } from '../../components/Money';
import { BANK_TIME_ZONE } from '../../clock';
import { t } from '../../i18n';
import type { Money } from '../../money';
import { ConfirmItsYou } from '../stepup/ConfirmItsYou';
import { FailureHint } from './FailureLine';
import { useAttempt } from './useAttempt';

export type Rows = ReadonlyArray<readonly [label: string, value: string]>;

export function Row({ k, v }: { k: string; v: string }) {
  return (
    <div className="kv">
      <dt>{k}</dt>
      <dd>{v}</dd>
    </div>
  );
}

const clockTime = (iso: string) =>
  new Intl.DateTimeFormat('en-SG', {
    timeZone: BANK_TIME_ZONE,
    hour: 'numeric',
    minute: '2-digit',
  }).format(new Date(iso));

export interface SavePayee {
  /** The name on the "Save … as a payee" link. */
  label: string;
  input: AddPayeeInput;
  /** What the step-up approves (action PAYEE_ADD). */
  binding: Record<string, string>;
}

interface Props {
  amount: Money;
  name: string;
  rows: Rows;
  completedAt?: string | undefined;
  /** The hub's reference of the settled payment, the one the customer quotes to the bank (#597). */
  hubReference?: string | undefined;
  save?: SavePayee | undefined;
  /** Words for a payment that is not an account payment, for example a bill. */
  copy?: { sent: string; note?: string | undefined } | undefined;
  onDone: () => void;
}

/** The result of a payment that arrived, with the next steps: save the payee, done. */
export function Sent({ amount, name, rows, completedAt, hubReference, save, copy, onDone }: Props) {
  const add = useAddPayee();
  const attempt = useAttempt('save');
  const saveKey = useRef(crypto.randomUUID());
  const [phase, setPhase] = useState<'idle' | 'working' | 'stepup' | 'saved' | 'error'>('idle');
  const aborted = useRef(false);

  const done = () => setPhase('saved');
  const trySave = async () => {
    if (!save) return;
    aborted.current = false;
    setPhase('working');
    attempt.clear();
    try {
      await add.mutateAsync({
        input: save.input,
        idempotencyKey: saveKey.current,
      });
      done();
    } catch (e) {
      if (e instanceof ApiError && e.code === 'PAYEE_EXISTS') return done();
      if (e instanceof ApiError && e.code === 'STEP_UP_REQUIRED') return setPhase('stepup');
      attempt.fail(e, t('save.fail'));
      setPhase('error');
    }
  };

  if (phase === 'stepup' && save) {
    return (
      <ConfirmItsYou
        action="PAYEE_ADD"
        binding={save.binding}
        doing="save"
        onToken={async (token, key) => {
          try {
            await add.mutateAsync({
              input: save.input,
              idempotencyKey: key,
              stepUpToken: token,
            });
          } catch (e) {
            if (!(e instanceof ApiError && e.code === 'PAYEE_EXISTS')) throw e;
          }
          done();
        }}
        onCancel={() => setPhase('idle')}
      />
    );
  }

  return (
    <JourneyView
      variant="receipt"
      sheetClass="rcptsheet"
      mark={<Icon name="check" />}
      after={
        <Dock>
          {save ? (
            phase === 'saved' ? (
              <p className="savepayee done" role="status">
                <Icon name="check" />
                {t('save.saved')}
              </p>
            ) : (
              <>
                {phase === 'error' && attempt.notice ? <FailureHint notice={attempt.notice} /> : null}
                <button type="button" className="savepayee" disabled={phase === 'working' || attempt.waiting} onClick={() => void trySave()}>
                  {phase === 'working' ? t('save.saving') : t('save.link', { name: save.label })}
                </button>
              </>
            )
          ) : null}
          <button type="button" className="btn primary" onClick={onDone}>
            {t('receipt.done')}
          </button>
        </Dock>
      }
    >
      <div className="rcpthead">
        <div className="caps accent kicker">{copy?.sent ?? t('acct.sent')}</div>
        <MoneyDisplay money={amount} className="big disp" />
        <div className="sendto">
          {t('acct.sentTo')} <b>{name}</b>
        </div>
        {copy?.note ? <p className="hint centered">{copy.note}</p> : null}
      </div>
      <dl className="jrows">
        {completedAt ? <Row k={t('receipt.time')} v={t('sent.at', { time: clockTime(completedAt) })} /> : null}
        {rows.map(([k, v]) => (
          <Row key={k} k={k} v={v} />
        ))}
        {hubReference ? <Row k={t('receipt.bankRef')} v={hubReference} /> : null}
      </dl>
    </JourneyView>
  );
}
