import { useEffect, useState, type ReactNode } from 'react';
import { fetchHolderName, useBanks } from '../../api/payeesApi';
import { useQuery } from '@tanstack/react-query';
import { fetchPayment, useCreatePayment, useRefreshBalances } from '../../api/queries';
import { useScheduleMade } from '../../api/scheduledApi';
import { usePaymentOutcome } from '../../api/usePaymentOutcome';
import { useRereadStatus } from '../../api/useRereadStatus';
import { duplicateOf, holdOf } from '../../api/types';
import { DuplicateWarning, maskedName } from '../duplicate/DuplicateWarning';
import { HoldView } from '../hold/HoldView';
import type { Account, Participant, Payee } from '../../api/types';
import { AmountFigure, AmountKeys } from '../../components/AmountPad';
import { AppBar, Dock, ErrorBanner, JRow, JourneyView } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { MoneyDisplay } from '../../components/Money';
import { NoticeView } from '../../components/NoticeView';
import { SourcePicker, SourceRow } from '../../components/SourcePicker';
import { OWN_BANK_CODE } from '../../config';
import { t } from '../../i18n';
import { formatMoney, parseAmountInput, toAmountInput } from '../../money';
import type { Again } from '../confirm/again';
import { coverOf } from '../confirm/cover';
import { ConfirmItsYou, deliverToPayment } from '../stepup/ConfirmItsYou';
import { FailureLine } from './FailureLine';
import { useAttempt } from './useAttempt';
import { useSource } from './useSource';
import { AlreadyScheduled } from '../schedule/already';
import { Booking } from '../schedule/Booking';
import { PAY_NOW, firstDayOf, formatDate, isLater, repeatLine, repeatReady, scheduleFields, todayIso, type Schedule } from '../schedule/schedule';
import { useReviewDay } from '../schedule/useReviewDay';
import { RepeatScreen, WhenRow, WhenScreen } from '../schedule/When';
import { HarbourRefusal } from '../refusal/HarbourRefusal';
import type { Rejection } from '../refusal/refusal';
import { rejectionOf } from '../refusal/resolve';
import { Row, Sent, type Rows, type SavePayee } from './Sent';

type Step = 'to' | 'banks' | 'source' | 'name' | 'amount' | 'when' | 'repeat' | 'review' | 'stepup' | 'sending' | 'booking' | 'rejected';

interface Props {
  accounts: ReadonlyArray<Account>;
  /** Paying a saved payee skips the bank, account and name steps. */
  payee?: Payee | null;
  /** What a payment that was not sent already said: the amount and the account to pay from. */
  again?: Again | null | undefined;
  onExit: () => void;
  onUpcoming: () => void;
  /** Where "Open Money Lock" goes from a refusal about locked money. */
  onOpenMoneyLock?: (() => void) | undefined;
  onOpenLimits?: (() => void) | undefined;
}

export function PayAccount({ accounts, payee, again, onExit, onUpcoming, onOpenMoneyLock, onOpenLimits }: Props) {
  const banks = useBanks();
  const [from, setFrom] = useSource(accounts, again?.fromAccountId);
  const currency = from?.balance.currency ?? 'SGD';
  const [step, setStep] = useState<Step>(payee ? 'amount' : 'to');
  /** What Review tells: the payee is new to the customer. */
  const firstPayment = !payee || payee.newPayee === true;
  const [bank, setBank] = useState<Participant | null>(null);
  const [number, setNumber] = useState('');
  const [name, setName] = useState(payee?.name ?? '');
  const [nameFromBank, setNameFromBank] = useState(false);
  const [text, setText] = useState(again?.amount ? toAmountInput(again.amount) : '');
  const [schedule, setSchedule] = useState<Schedule>(PAY_NOW);
  const made = useScheduleMade();
  const [intentKey, setIntentKey] = useState<string | null>(null);
  const [intentDay, setIntentDay] = useState<string | null>(null);
  const [paymentId, setPaymentId] = useState<string | null>(null);
  const [rejection, setRejection] = useState<Rejection | null>(null);

  const payeeBank = payee?.bankCode ? banks.data?.find((b) => b.bankCode === payee.bankCode) : undefined;
  const bankName = payee ? (payeeBank?.bankName ?? payee.bankCode ?? '') : (bank?.bankName ?? '');
  const accountNumber = payee ? (payee.accountId ?? '') : number.trim();
  const minor = parseAmountInput(text, currency);
  const amount = minor === null ? null : { currency, amountMinor: minor };

  const editSchedule = (s: Schedule) => {
    setSchedule(s);
    setIntentKey(null);
  };
  const restart = () => {
    setText('');
    setSchedule(PAY_NOW);
    setIntentKey(null);
    setPaymentId(null);
    setRejection(null);
    setStep(payee ? 'amount' : 'to');
  };
  /** Back to the amount with the same payee, as a new intent. */
  const changeAmount = (next = '') => {
    setText(next);
    setIntentKey(null);
    setPaymentId(null);
    setRejection(null);
    setStep('amount');
  };

  if (!from) return null;

  switch (step) {
    case 'to':
      return (
        <ToStep
          bank={bank}
          number={number}
          onNumber={(v) => {
            setNumber(v);
            setIntentKey(null);
          }}
          onPickBank={() => setStep('banks')}
          banksLoading={banks.isPending}
          onBack={onExit}
          onNext={(holder) => {
            setName(holder ?? '');
            setNameFromBank(holder !== null);
            setStep('name');
          }}
        />
      );
    case 'banks':
      return (
        <BankList
          banks={banks.data ?? []}
          selected={bank?.bankCode ?? null}
          loading={banks.isPending}
          failed={banks.isLoadingError}
          onRetry={() => void banks.refetch()}
          onBack={() => setStep('to')}
          onChoose={(b) => {
            setBank(b);
            setIntentKey(null);
            setStep('to');
          }}
        />
      );
    case 'name':
      return (
        <NameStep
          bankName={bankName}
          number={number}
          name={name}
          fromBank={nameFromBank}
          onName={(v) => {
            setName(v);
            setIntentKey(null);
          }}
          onBack={() => setStep('to')}
          onNext={() => setStep('amount')}
        />
      );
    case 'amount':
      return (
        <PayAmount
          name={name}
          sub={`${bankName} ••• ${accountNumber.slice(-4)}`}
          from={from}
          text={text}
          currency={currency}
          canReview={!!amount && repeatReady(schedule)}
          when={<WhenRow schedule={schedule} onOpen={() => setStep('when')} />}
          onText={(v) => {
            setText(v);
            setIntentKey(null);
          }}
          onBack={payee ? onExit : () => setStep('name')}
          onReview={() => setStep('review')}
        />
      );
    case 'when':
      return <WhenScreen schedule={schedule} onChange={editSchedule} onRepeat={() => setStep('repeat')} onBack={() => setStep('amount')} />;
    case 'repeat':
      return <RepeatScreen schedule={schedule} onChange={editSchedule} onBack={() => setStep('when')} />;
    case 'source':
      return <SourcePicker accounts={accounts} selected={from.accountId} onBack={() => setStep('review')} onChoose={(a) => { setFrom(a); setIntentKey(null); setStep('review'); }} />;
    case 'review':
      return amount ? (
        <ReviewStep
          many={accounts.length > 1}
          onPickSource={() => setStep('source')}
          from={from}
          name={name}
          bankName={bankName}
          accountNumber={accountNumber}
          bankCode={payee?.bankCode ?? bank?.bankCode ?? ''}
          payee={payee ?? null}
          amount={amount}
          schedule={schedule}
          intentKey={intentKey}
          intentDay={intentDay}
          onKey={(k, d) => {
            setIntentKey(k);
            setIntentDay(d);
          }}
          onBack={() => setStep('amount')}
          onAccepted={(id, needsStepUp) => {
            setPaymentId(id);
            // A schedule asks for the code itself, when the bank says so.
            setStep(isLater(schedule) ? 'booking' : needsStepUp ? 'stepup' : 'sending');
          }}
        />
      ) : null;
    case 'stepup':
      return paymentId && amount ? (
        <FirstCode
          paymentId={paymentId}
          to={name}
          account={maskAccount(accountNumber)}
          // It may have ended before it asked for this. The next step shows how it stands, and asks again if it still has to.
          onDone={() => setStep('sending')}
          onCancel={onExit}
        />
      ) : null;
    case 'sending':
      return paymentId && amount ? (
        <Sending
          paymentId={paymentId}
          amount={amount}
          name={name}
          firstPayment={firstPayment}
          rows={[
            [t('acct.rowBank'), bankName],
            [t('acct.rowAccount'), maskAccount(accountNumber)],
            [t('acct.rowFrom'), `${from.name} ••• ${from.maskedNumber}`],
          ]}
          savePayee={payee ? undefined : { label: name, input: { name: name.trim(), accountNumber: accountNumber, bankCode: bank?.bankCode ?? '' }, binding: { payeeType: 'ACCOUNT', payeeRef: `${bank?.bankCode ?? ''}:${accountNumber}` } }}
          onReject={(r) => {
            setRejection(r);
            setStep('rejected');
          }}
          onExit={onExit}
        />
      ) : null;
    case 'booking':
      return paymentId && amount ? (
        <Booking
          paymentId={paymentId}
          amount={amount}
          who={name}
          firstPayment={firstPayment}
          account={maskAccount(accountNumber)}
          yearly={schedule.repeat === 'YEARLY'}
          plan={schedule.repeat !== 'none' ? { firstDay: firstDayOf(schedule, intentDay ?? todayIso()) ?? '', repeats: repeatLine(schedule) } : undefined}
          rows={[
            [t('acct.rowTo'), maskedName(name)],
            [t('acct.rowBank'), bankName],
            [t('acct.rowAccount'), maskAccount(accountNumber)],
            [t('acct.rowFrom'), `${from.name} ••• ${from.maskedNumber}`],
            ...(schedule.repeat !== 'none' ? ([[t('bill.row.repeats'), repeatLine(schedule)]] as const) : []),
          ]}
          onBooked={(day) => made(schedule.repeat === 'none' ? { paymentId, who: maskedName(name), amount, day } : null)}
          onReject={(r) => {
            setRejection(r);
            setStep('rejected');
          }}
          onSeeUpcoming={onUpcoming}
          onExit={onExit}
        />
      ) : null;
    case 'rejected':
      return (
        <HarbourRefusal
          route="account"
          paymentId={paymentId}
          rejection={rejection}
          amount={amount}
          toName={name}
          enteredName={name}
          onSend={changeAmount}
          onChange={() => changeAmount()}
          onAgain={restart}
          onExit={onExit}
          onOpenMoneyLock={onOpenMoneyLock}
          onOpenLimits={onOpenLimits}
        />
      );
  }
}

/** How much: the payee on the sheet, the figure, and the keypad pinned above the dock (the frame of the transfer amount). */
export function PayAmount(props: {
  /** The bank's name of a payment type it added; without one the screen asks how much (#682). */
  title?: string | undefined;
  name: string;
  sub: string;
  from: Account;
  text: string;
  currency: string;
  canReview: boolean;
  /** The row that opens the day and the repeat, for a payment the bank can hold for a later day. */
  when?: ReactNode;
  onText: (next: string) => void;
  onBack: () => void;
  onReview: () => void;
}) {
  const { from } = props;
  return (
    <JourneyView
      title={props.title ?? t('acct.amount')}
      onBack={props.onBack}
      sheetClass="amountsheet"
      after={
        <>
          <AmountKeys text={props.text} currency={props.currency} onChange={props.onText} />
          <Dock>
            <button type="button" className="btn primary" disabled={!props.canReview} onClick={props.onReview}>
              {t('acct.review')}
            </button>
          </Dock>
        </>
      }
    >
      <dl className="jrows compact">
        <JRow label={t('acct.rowTo')} sub={props.sub}>
          {props.name}
        </JRow>
      </dl>
      <div className="caps amtlabel">{t('transfer.amount')}</div>
      <AmountFigure text={props.text} currency={props.currency} />
      <div className="hint">{t('transfer.availableIn', { amount: formatMoney(from.availableBalance), name: from.name })}</div>
      {props.when}
    </JourneyView>
  );
}

/** The length check runs first, so the server-supplied pattern only ever sees a short string. */
function formatOk(bank: Participant, number: string): boolean {
  const n = number.trim();
  if (n.length < bank.minLength || n.length > bank.maxLength) return false;
  try {
    return new RegExp(bank.accountFormatRegex).test(n);
  } catch {
    return true;
  }
}

/** Only the last four characters of an account number are shown on review and result screens. */
export const maskAccount = (n: string) => `••• ${n.slice(-4)}`;

function ToStep(props: {
  bank: Participant | null;
  number: string;
  banksLoading: boolean;
  onNumber: (v: string) => void;
  onPickBank: () => void;
  onBack: () => void;
  onNext: (holderName: string | null) => void;
}) {
  const { bank, number } = props;
  const [checking, setChecking] = useState(false);
  const attempt = useAttempt('check');
  const { notice } = attempt;
  const [touched, setTouched] = useState(false);
  const own = bank?.bankCode === OWN_BANK_CODE;
  const valid = !!bank && formatOk(bank, number);

  const next = () => {
    if (!bank || !valid) {
      setTouched(true);
      return;
    }
    if (!own) return props.onNext(null);
    setChecking(true);
    attempt.dismiss();
    fetchHolderName(number.trim()).then(
      (holder) => {
        setChecking(false);
        props.onNext(holder);
      },
      (e: unknown) => {
        setChecking(false);
        attempt.fail(e);
      },
    );
  };

  if (notice) {
    return (
      <NoticeView
        title={notice.title}
        body={notice.body}
        tone={notice.tone}
        primary={{ label: notice.tone === 'error' ? t('acct.changeNumber') : t('common.retry'), disabled: attempt.waiting, onClick: () => (notice.tone === 'error' ? attempt.dismiss() : next()) }}
        secondary={{ label: t('common.back'), onClick: attempt.dismiss }}
      />
    );
  }

  return (
    <div className="view">
      <AppBar title={t('acct.title')} onBack={props.onBack} />
      <div className="content">
        <div className="caps fieldlbl">{t('acct.bank')}</div>
        <button type="button" className="acct bankbtn" onClick={props.onPickBank}>
          <span>
            <div className="n">{bank ? bank.bankName : t('acct.chooseBank')}</div>
          </span>
          <Icon name="chev" />
        </button>
        <label className="caps fieldlbl" htmlFor="acct-number">
          {t('acct.number')}
        </label>
        <div className={touched && !valid && bank ? 'field error' : 'field'}>
          <input
            id="acct-number"
            inputMode="numeric"
            autoComplete="off"
            value={number}
            placeholder={bank ? t('acct.numberPh', { min: String(bank.minLength), max: String(bank.maxLength) }) : t('acct.numberPhNoBank')}
            onChange={(e) => props.onNumber(e.target.value)}
            onBlur={() => setTouched(true)}
          />
        </div>
        {touched && bank && !valid ? <p className="hint error">{t('acct.numberBad', { min: String(bank.minLength), max: String(bank.maxLength) })}</p> : null}
      </div>
      <Dock>
        <button type="button" className="btn primary" disabled={checking || !bank || number.trim() === ''} onClick={next}>
          {checking ? t('acct.checking') : t('common.continue')}
        </button>
      </Dock>
    </div>
  );
}

function BankList(props: {
  banks: Participant[];
  selected: string | null;
  loading: boolean;
  failed: boolean;
  onRetry: () => void;
  onBack: () => void;
  onChoose: (b: Participant) => void;
}) {
  return (
    <div className="view">
      <AppBar title={t('acct.chooseBank')} onBack={props.onBack} />
      <div className="content listpad">
        {props.failed ? (
          <>
            <ErrorBanner>{t('err.unavailable.body')}</ErrorBanner>
            <button type="button" className="btn quiet" onClick={props.onRetry}>
              {t('common.retry')}
            </button>
          </>
        ) : props.loading ? (
          <div className="skeleton skelrow" aria-label={t('common.loading')} />
        ) : (
          <ul className="panelcard" aria-label={t('acct.chooseBank')}>
            {props.banks.map((b) => {
              const on = b.bankCode === props.selected;
              return (
                <li key={b.bankCode}>
                  <button type="button" className="lrow" aria-pressed={on} onClick={() => props.onChoose(b)}>
                    <span className="tx">
                      <b>{b.bankName}</b>
                    </span>
                    <span className={on ? 'radio on' : 'radio'}>{on ? <Icon name="check" /> : null}</span>
                  </button>
                </li>
              );
            })}
          </ul>
        )}
      </div>
    </div>
  );
}

function NameStep(props: { bankName: string; number: string; name: string; fromBank: boolean; onName: (v: string) => void; onBack: () => void; onNext: () => void }) {
  const { fromBank, name } = props;
  return (
    <div className="view">
      <AppBar title={t('acct.title')} onBack={props.onBack} />
      <div className="content">
        <div className="caps accent fieldlbl">{fromBank ? t('acct.nameOwn', { bank: props.bankName }) : t('acct.nameTyped')}</div>
        {fromBank ? (
          <div className="who">
            <div className="n" data-testid="holder-name">
              {name}
            </div>
            <div className="s">
              {props.bankName} ••• {props.number.trim().slice(-4)}
            </div>
          </div>
        ) : (
          <>
            <label className="sr-only" htmlFor="acct-name">
              {t('acct.nameTyped')}
            </label>
            <div className="field">
              <input id="acct-name" autoComplete="off" maxLength={140} placeholder={t('acct.namePh')} value={name} onChange={(e) => props.onName(e.target.value)} />
            </div>
            <p className="hint">{t('acct.nameHint')}</p>
          </>
        )}
      </div>
      <Dock>
        <button type="button" className="btn primary" disabled={name.trim() === ''} onClick={props.onNext}>
          {fromBank ? t('acct.confirmName') : t('common.continue')}
        </button>
      </Dock>
    </div>
  );
}

function ReviewStep(props: {
  from: Account;
  name: string;
  bankName: string;
  accountNumber: string;
  bankCode: string;
  payee: Payee | null;
  amount: { currency: string; amountMinor: number };
  schedule: Schedule;
  intentKey: string | null;
  intentDay: string | null;
  many: boolean;
  onPickSource: () => void;
  onKey: (k: string, day: string) => void;
  onBack: () => void;
  onAccepted: (paymentId: string, needsStepUp: boolean) => void;
}) {
  const { from, payee, amount, schedule } = props;
  const later = isLater(schedule);
  const review = useReviewDay({ key: props.intentKey, day: props.intentDay });
  const day = firstDayOf(schedule, review.day) ?? undefined;
  const create = useCreatePayment();
  const attempt = useAttempt(later ? 'schedule' : 'payment');

  const send = () => {
    // The day "now" stands for was fixed when Review opened; if the bank's day has moved on, show it again and send nothing.
    if (!review.allow(schedule)) return;
    const key = props.intentKey ?? crypto.randomUUID();
    props.onKey(key, review.day);
    attempt.clear();
    create.mutate(
      {
        idempotencyKey: key,
        body: {
          type: 'SG_FAST_ACCOUNT',
          fromAccountId: from.accountId,
          creditorAccount: { accountNumber: props.accountNumber, bankCode: props.bankCode, name: props.name.trim() },
          amount,
          ...(payee ? { payeeId: payee.payeeId } : {}),
          ...scheduleFields(schedule, review.day),
        },
      },
      {
        onSuccess: (a) => props.onAccepted(a.paymentId, payee?.newPayee === true),
        onError: (e) => attempt.fail(e),
      },
    );
  };

  return (
    <JourneyView
      title={t('acct.review')}
      onBack={props.onBack}
      after={
        <Dock>
          <button type="button" className="btn primary" disabled={create.isPending || attempt.waiting} onClick={send}>
            {create.isPending ? t(later ? 'bill.working' : 'transfer.working') : attempt.notice?.tone === 'wait' ? t('common.retry') : t(later ? 'bill.schedule' : 'acct.send', { amount: formatMoney(amount) })}
          </button>
        </Dock>
      }
    >
      <div className="caps">{t(later ? 'bill.review.scheduling' : 'acct.paying')}</div>
      <MoneyDisplay money={amount} className="big disp" />
      <dl className="jrows">
        <Row k={t('acct.rowTo')} v={props.name} />
        <Row k={t('acct.rowBank')} v={props.bankName} />
        <Row k={t('acct.rowAccount')} v={maskAccount(props.accountNumber)} />
        <SourceRow account={from} many={props.many} onPick={props.onPickSource} />
        {day ? <Row k={t('bill.row.when')} v={formatDate(day, schedule.repeat === 'YEARLY')} /> : <Row k={t('acct.arrives')} v={t('acct.instantly')} />}
        {schedule.repeat !== 'none' ? <Row k={t('bill.row.repeats')} v={repeatLine(schedule)} /> : null}
      </dl>
      {day ? <AlreadyScheduled to={{ name: props.name, accountNumber: props.accountNumber }} amount={amount} day={day} /> : null}
      {review.moved ? <p className="hint" role="status">{t('sched.dayMoved')}</p> : null}
      {later ? <p className="hint">{t('sched.shift')}</p> : null}
      {!payee || payee.newPayee ? <p className="hint">{t('acct.newPayee')}</p> : null}
      <FailureLine notice={attempt.notice} />
    </JourneyView>
  );
}

/** The code the bank asks for before the payment is sent, over the payment it is for. */
function FirstCode(props: { paymentId: string; to: string; account: string; onDone: () => void; onCancel: () => void }) {
  const { paymentId } = props;
  const read = useQuery({ queryKey: ['payment-auth', paymentId], retry: false, queryFn: async () => (await fetchPayment(paymentId)).payment });
  return (
    <ConfirmItsYou
      action="PAYMENT_ORDER_SIGN"
      binding={{ paymentId }}
      {...coverOf(read.data, { to: props.to, account: props.account, first: true })}
      reading={read.isFetching}
      reread={() => void read.refetch()}
      doing="payment"
      onToken={async (token, key, left) => {
        await deliverToPayment(paymentId, token, key, left);
        props.onDone();
      }}
      onNotPending={props.onDone}
      onCancel={props.onCancel}
    />
  );
}

export function Sending(props: {
  paymentId: string;
  amount: { currency: string; amountMinor: number };
  name: string;
  /** The payee is a biller of the bank's list, so its name is never masked. */
  biller?: boolean | undefined;
  /** Review said the payee is new to the customer: the code sheet says so in one line. */
  firstPayment?: boolean | undefined;
  /** What the result lists under the amount: where it went and where it came from. */
  rows: Rows;
  savePayee?: SavePayee | undefined;
  /** Words for a payment that is not an account payment, for example a bill. */
  copy?: { sending: string; sent: string; note?: string | undefined } | undefined;
  onReject: (rejection: Rejection) => void;
  onExit: () => void;
}) {
  const { paymentId, amount, name } = props;
  const { status, channel } = usePaymentOutcome(paymentId);
  const again = useRereadStatus(paymentId);
  const refresh = useRefreshBalances();
  const [confirmed, setConfirmed] = useState(false);
  const [dupAnswered, setDupAnswered] = useState(false);
  const state: string | undefined = status?.status;
  // What the approval covers: the payee's account line, never the "From" line.
  const signAccount = props.rows.filter(([k]) => k !== t('acct.rowFrom')).at(-1)?.[1];

  useEffect(() => {
    const left = new AbortController();
    if (state === 'REJECTED') {
      void rejectionOf(paymentId, status, left.signal).then((r) => {
        if (!left.signal.aborted) props.onReject(r);
      });
    } else if (state === 'COMPLETED') void refresh();
    return () => left.abort();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [state]);

  // The server moves the payment to PENDING_AUTH when it needs the customer's confirmation.
  if (state === 'PENDING_AUTH' && !confirmed) {
    return (
      <ConfirmItsYou
        action="PAYMENT_ORDER_SIGN"
        binding={{ paymentId }}
        {...coverOf(status?.amount ? status : again.data, { to: name, account: signAccount, first: props.firstPayment })}
        reading={again.reading}
        reread={again.reread}
        doing="payment"
        onToken={async (token, key, left) => {
          await deliverToPayment(paymentId, token, key, left);
          setConfirmed(true);
        }}
        onCancel={props.onExit}
      />
    );
  }

  // Held for a call-back: the status stays PENDING and carries the hold. Any other shape is shown as still sending.
  const hold = state === 'PENDING' ? holdOf(status) : null;
  if (hold) return <HoldView hold={hold} onDone={props.onExit} />;

  // The repeat warning: the payment stays PENDING until the customer answers once.
  const earlier = state === 'PENDING' && !dupAnswered ? duplicateOf(status) : null;
  if (earlier) return <DuplicateWarning paymentId={paymentId} earlier={earlier} amount={amount} name={name} biller={props.biller} onAnswered={() => setDupAnswered(true)} />;

  if (state === 'COMPLETED') {
    return (
      <Sent
        amount={amount}
        name={name}
        completedAt={status?.completedAt}
        hubReference={status?.hubReference}
        save={props.savePayee}
        copy={props.copy ? { sent: props.copy.sent, note: props.copy.note } : undefined}
        rows={props.rows}
        onDone={props.onExit}
      />
    );
  }

  return (
    <JourneyView variant="sending" sheetClass="sendsheet">
      <div role="status" aria-live="polite">
        <div className="caps accent kicker">{t('transfer.sendingKicker')}</div>
        <h2 className="sendhead">{props.copy?.sending ?? t('transfer.sending', { amount: formatMoney(amount) })}</h2>
        <p className="sendto">{t('acct.sendingTo', { name })}</p>
        <ol className="steps">
          <li className="done">{t('transfer.step.checked')}</li>
          <li className="here">{t('transfer.step.sent')}</li>
          <li>{t('transfer.step.arrived')}</li>
        </ol>
        <p className="caps live">{t(channel === 'push' ? 'transfer.status.live' : 'transfer.status.polling')}</p>
      </div>
    </JourneyView>
  );
}

