import type { Again } from '../confirm/again';
import { useMemo, useState } from 'react';
import { ApiError } from '../../api/client';
import { checkBillReference, readBillerFigures, useBillers } from '../../api/billsApi';
import { useCreatePayment } from '../../api/queries';
import { useScheduleMade } from '../../api/scheduledApi';
import type { Account, Biller, BillerFigures } from '../../api/types';
import { AmountPad } from '../../components/AmountPad';
import { AppBar, Dock, ErrorBanner } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { MoneyDisplay } from '../../components/Money';
import { SourcePicker, SourceRow } from '../../components/SourcePicker';
import { t } from '../../i18n';
import { formatMoney, parseAmountInput, toAmountInput, type Money } from '../../money';
import { FailureLine } from '../payacct/FailureLine';
import { useAttempt } from '../payacct/useAttempt';
import { useSource } from '../payacct/useSource';
import { Sending } from '../payacct/PayAccount';
import { Row } from '../payacct/Sent';
import { AlreadyScheduled } from '../schedule/already';
import { Booking } from '../schedule/Booking';
import { HarbourRefusal } from '../refusal/HarbourRefusal';
import type { Rejection } from '../refusal/refusal';
import { PAY_NOW, firstDayOf, formatDate, isLater, repeatLine, repeatReady, scheduleFields, todayIso, type Schedule } from '../schedule/schedule';
import { useReviewDay } from '../schedule/useReviewDay';
import { RepeatScreen, WhenRow, WhenScreen } from '../schedule/When';
import { fitsFormat, maskReference, normaliseReference } from './mask';

type Step = 'list' | 'ref' | 'card' | 'amount' | 'when' | 'repeat' | 'source' | 'review' | 'sending' | 'booking' | 'refused';
type CardChoice = 'stmt' | 'min' | 'instalment' | 'other';

const isOwn = (b: Biller) => b.kind === 'OWN_CARD' || b.kind === 'OWN_LOAN';
const kindKey = (b: Biller) => (b.kind === 'OWN_CARD' ? 'card' : b.kind === 'OWN_LOAN' ? 'loan' : 'bill');

interface Props {
  /** What a payment that was not sent already said: the amount and the account to pay from. */
  again?: Again | null | undefined;
  accounts: ReadonlyArray<Account>;
  onExit: () => void;
  onUpcoming: () => void;
  /** Where "Open Money Lock" goes from a refusal about locked money. */
  onOpenMoneyLock?: (() => void) | undefined;
  onOpenLimits?: (() => void) | undefined;
}

/** Pay a biller, the bank's own card or loan included. The server decides every check; this flow gathers the answers. */
export function PayBill({ accounts, again, onExit, onUpcoming, onOpenMoneyLock, onOpenLimits }: Props) {
  const billers = useBillers();
  const [step, setStep] = useState<Step>('list');
  const [biller, setBiller] = useState<Biller | null>(null);
  const [ref, setRef] = useState('');
  const [figures, setFigures] = useState<BillerFigures | null>(null);
  const [text, setText] = useState(again?.amount ? toAmountInput(again.amount) : '');
  const [schedule, setSchedule] = useState<Schedule>(PAY_NOW);
  const [from, setFrom] = useSource(accounts, again?.fromAccountId);
  const [intentKey, setIntentKey] = useState<string | null>(null);
  const [intentDay, setIntentDay] = useState<string | null>(null);
  const [paymentId, setPaymentId] = useState<string | null>(null);
  const [rejection, setRejection] = useState<Rejection | null>(null);
  const made = useScheduleMade();

  const currency = from?.balance.currency ?? 'SGD';
  const minor = parseAmountInput(text, currency);
  const amount: Money | null = minor === null ? null : { currency, amountMinor: minor };
  const reference = normaliseReference(ref);
  const masked = maskReference(reference);
  const refLabel = biller ? t(`bill.ref.label.${kindKey(biller)}` as 'bill.ref.label.bill') : '';

  const edit = <T,>(set: (v: T) => void) => (v: T) => {
    set(v);
    setIntentKey(null);
  };
  /** Back to the amount for the same biller, as a new intent. */
  const restart = (next?: string) => {
    if (next !== undefined) setText(next);
    setIntentKey(null);
    setPaymentId(null);
    setRejection(null);
    setStep('amount');
  };

  if (!from) return null;

  switch (step) {
    case 'list':
      return (
        <BillerList
          billers={billers.data ?? []}
          loading={billers.isPending}
          failed={billers.isLoadingError}
          onRetry={() => void billers.refetch()}
          onBack={onExit}
          onChoose={(b) => {
            setBiller(b);
            setRef('');
            setFigures(null);
            setStep('ref');
          }}
        />
      );
    case 'ref':
      return biller ? (
        <RefStep
          biller={biller}
          value={ref}
          label={refLabel}
          onChange={setRef}
          onBack={() => setStep('list')}
          onChecked={async () => {
            if (!isOwn(biller)) return setStep('amount');
            // The figures are a help. When the processor returns none the payment is still allowed (D-114).
            const found = await readBillerFigures(biller.billerCode, reference).catch(() => null);
            setFigures(found);
            if (found && (found.statementBalance || found.minimumDue || found.instalment)) setStep('card');
            else setStep('amount');
          }}
          reference={reference}
        />
      ) : null;
    case 'card':
      return biller && figures ? (
        <CardStep
          biller={biller}
          masked={masked}
          figures={figures}
          onBack={() => setStep('ref')}
          onChoose={(m) => {
            setText(m ? toAmountInput(m) : '');
            setIntentKey(null);
            setStep('amount');
          }}
        />
      ) : null;
    case 'when':
      return <WhenScreen schedule={schedule} onChange={edit(setSchedule)} onRepeat={() => setStep('repeat')} onBack={() => setStep('amount')} />;
    case 'repeat':
      return <RepeatScreen schedule={schedule} onChange={edit(setSchedule)} onBack={() => setStep('when')} />;
    case 'source':
      return (
        <SourcePicker
          accounts={accounts}
          selected={from.accountId}
          onBack={() => setStep('review')}
          onChoose={(a) => {
            setFrom(a);
            setIntentKey(null);
            setStep('review');
          }}
        />
      );
    case 'amount':
      return biller ? (
        <div className="view">
          <AppBar title={t(biller.kind === 'OWN_CARD' ? 'bill.card.title' : biller.kind === 'OWN_LOAN' ? 'bill.loan.title' : 'bill.title')} onBack={() => setStep(figures ? 'card' : 'ref')} />
          <div className="content amountwrap">
            <div className="who">
              <div className="caps">{t('sched.to')}</div>
              <div className="n">{biller.billerName}</div>
              <div className="s">{t('bill.ref.shown', { label: refLabel, masked })}</div>
            </div>
            <AmountPad text={text} currency={currency} onChange={edit(setText)} />
            <p className="hint">{t('transfer.availableIn', { amount: formatMoney(from.availableBalance), name: from.name })}</p>
            <WhenRow schedule={schedule} onOpen={() => setStep('when')} />
          </div>
          <Dock>
            <button type="button" className="btn primary" disabled={!amount || !repeatReady(schedule)} onClick={() => setStep('review')}>
              {t('acct.review')}
            </button>
          </Dock>
        </div>
      ) : null;
    case 'review':
      return biller && amount ? (
        <ReviewStep
          biller={biller}
          from={from}
          many={accounts.length > 1}
          amount={amount}
          masked={masked}
          refLabel={refLabel}
          reference={reference}
          schedule={schedule}
          intentKey={intentKey}
          intentDay={intentDay}
          onKey={(k, d) => {
            setIntentKey(k);
            setIntentDay(d);
          }}
          onPickSource={() => setStep('source')}
          onBack={() => setStep('amount')}
          onAccepted={(id) => {
            setPaymentId(id);
            setStep(isLater(schedule) ? 'booking' : 'sending');
          }}
        />
      ) : null;
    case 'sending':
      return biller && amount && paymentId ? (
        <Sending
          paymentId={paymentId}
          amount={amount}
          name={biller.billerName}
          biller
          copy={{ sending: t('bill.sending', { amount: formatMoney(amount) }), sent: t('bill.paid'), note: biller.kind === 'OWN_CARD' ? t('bill.paid.card') : undefined }}
          rows={[
            [t('bill.row.account'), masked],
            [t('acct.rowFrom'), `${from.name} ••• ${from.maskedNumber}`],
          ]}
          onReject={(r) => {
            setRejection(r);
            setStep('refused');
          }}
          onExit={onExit}
        />
      ) : null;
    case 'booking':
      return biller && amount && paymentId ? (
        <Booking
          paymentId={paymentId}
          amount={amount}
          who={biller.billerName}
          biller
          yearly={schedule.repeat === 'YEARLY'}
          plan={schedule.repeat !== 'none' ? { firstDay: firstDayOf(schedule, intentDay ?? todayIso()) ?? '', repeats: repeatLine(schedule) } : undefined}
          rows={[
            [t('sched.to'), biller.billerName],
            [t('sched.booked.from'), `${from.name} ••• ${from.maskedNumber}`],
            ...(schedule.repeat !== 'none' ? ([[t('bill.row.repeats'), repeatLine(schedule)]] as const) : []),
          ]}
          onBooked={(day) => made(schedule.repeat === 'none' ? { paymentId, who: biller.billerName, amount, day } : null)}
          onReject={(r) => {
            setRejection(r);
            setStep('refused');
          }}
          onSeeUpcoming={onUpcoming}
          onExit={onExit}
        />
      ) : null;
    case 'refused':
      return (
        <HarbourRefusal
          route="bill"
          paymentId={paymentId}
          rejection={rejection}
          amount={amount}
          toName={biller?.billerName ?? ''}
          onSend={restart}
          onChange={() => restart()}
          onExit={onExit}
          onOpenMoneyLock={onOpenMoneyLock}
          onOpenLimits={onOpenLimits}
        />
      );
  }
}

function BillerList(props: { billers: Biller[]; loading: boolean; failed: boolean; onRetry: () => void; onBack: () => void; onChoose: (b: Biller) => void }) {
  const [q, setQ] = useState('');
  const shown = useMemo(() => props.billers.filter((b) => b.billerName.toLowerCase().includes(q.trim().toLowerCase())), [props.billers, q]);
  const own = shown.filter(isOwn);
  const other = shown.filter((b) => !isOwn(b));
  const row = (b: Biller) => (
    <li key={b.billerCode}>
      <button type="button" className="lrow" onClick={() => props.onChoose(b)}>
        <span className={isOwn(b) ? 'tile' : 'tile sand'}>
          <Icon name="bill" />
        </span>
        <span className="tx">
          <b>{b.billerName}</b>
          <span>{t(`bill.kind.${kindKey(b)}` as 'bill.kind.other')}</span>
        </span>
        <Icon name="chev" />
      </button>
    </li>
  );
  return (
    <div className="view">
      <AppBar title={t('bill.title')} onBack={props.onBack} />
      <div className="content listpad">
        {props.failed ? (
          <>
            <ErrorBanner>{t('bill.loadFail')}</ErrorBanner>
            <button type="button" className="btn quiet" onClick={props.onRetry}>
              {t('common.retry')}
            </button>
          </>
        ) : props.loading ? (
          <div className="skeleton skelrow" aria-label={t('common.loading')} />
        ) : (
          <>
            <label className="field search">
              <span className="sr-only">{t('bill.search')}</span>
              <input value={q} placeholder={t('bill.search')} autoComplete="off" onChange={(e) => setQ(e.target.value)} />
            </label>
            {own.length ? (
              <>
                <div className="caps grouphead">{t('bill.group.own')}</div>
                <ul className="panelcard" aria-label={t('bill.group.own')}>{own.map(row)}</ul>
              </>
            ) : null}
            {other.length ? (
              <>
                <div className="caps grouphead">{t('bill.group.all')}</div>
                <ul className="panelcard" aria-label={t('bill.group.all')}>{other.map(row)}</ul>
              </>
            ) : null}
            {!own.length && !other.length ? <p className="hint">{t('bill.none')}</p> : null}
          </>
        )}
      </div>
    </div>
  );
}

function RefStep(props: { biller: Biller; label: string; value: string; reference: string; onChange: (v: string) => void; onBack: () => void; onChecked: () => Promise<void> }) {
  const { biller, value } = props;
  const [state, setState] = useState<'idle' | 'checking' | 'notFound'>('idle');
  const attempt = useAttempt('check');
  const fits = fitsFormat(biller.referenceRegex, value);

  const next = async () => {
    setState('checking');
    attempt.clear();
    try {
      await checkBillReference(biller.billerCode, props.reference);
      await props.onChecked();
    } catch (e) {
      if (e instanceof ApiError && e.code === 'BILLER_REFERENCE_INVALID') {
        setState('notFound');
        return;
      }
      attempt.fail(e);
      setState('idle');
    }
  };

  return (
    <div className="view">
      <AppBar title={biller.billerName} onBack={props.onBack} />
      <div className="content">
        <div className="whocard">
          <span className={isOwn(biller) ? 'tile' : 'tile sand'}>
            <Icon name="bill" />
          </span>
          <span className="tx">
            <b>{biller.billerName}</b>
            <span>{t(`bill.kind.${kindKey(biller)}` as 'bill.kind.other')}</span>
          </span>
        </div>
        <label className="caps fieldlbl" htmlFor="bill-ref">
          {props.label}
        </label>
        <div className={state === 'notFound' ? 'field error' : 'field'}>
          <input
            id="bill-ref"
            value={value}
            autoComplete="off"
            inputMode="text"
            maxLength={40}
            aria-invalid={state === 'notFound'}
            aria-describedby="bill-ref-hint"
            onChange={(e) => {
              props.onChange(e.target.value);
              setState('idle');
            }}
          />
        </div>
        <p id="bill-ref-hint" className={state === 'notFound' ? 'hint error' : 'hint'} role={state === 'notFound' ? 'alert' : undefined}>
          {state === 'notFound' ? (
            <>
              <Icon name="info" /> {t('bill.ref.notFound')}
            </>
          ) : fits ? (
            <>
              <Icon name="check" /> {t('bill.ref.ok')}
            </>
          ) : (
            t('bill.ref.hint')
          )}
        </p>
        <FailureLine notice={attempt.notice} />
      </div>
      <Dock>
        <button type="button" className="btn primary" disabled={!fits || state === 'checking' || attempt.waiting} onClick={() => void next()}>
          {state === 'checking' ? t('bill.ref.checking') : t('common.continue')}
        </button>
      </Dock>
    </div>
  );
}

function CardStep(props: { biller: Biller; masked: string; figures: BillerFigures; onBack: () => void; onChoose: (amount: Money | null) => void }) {
  const { figures, biller } = props;
  const [pick, setPick] = useState<CardChoice>(figures.statementBalance ? 'stmt' : figures.minimumDue ? 'min' : figures.instalment ? 'instalment' : 'other');
  const due = figures.dueDate ? t('bill.card.due', { date: formatDate(figures.dueDate) }) : '';
  const rows: Array<{ id: CardChoice; title: string; sub: string; money?: Money }> = [
    ...(figures.statementBalance ? [{ id: 'stmt' as const, title: t('bill.card.stmt'), sub: due, money: figures.statementBalance }] : []),
    ...(figures.minimumDue ? [{ id: 'min' as const, title: t('bill.card.min'), sub: due, money: figures.minimumDue }] : []),
    ...(figures.instalment ? [{ id: 'instalment' as const, title: t('bill.card.instalment'), sub: due, money: figures.instalment }] : []),
    { id: 'other', title: t('bill.card.other'), sub: t('bill.card.otherSub') },
  ];
  const chosen = rows.find((r) => r.id === pick);
  return (
    <div className="view">
      <AppBar title={t(biller.kind === 'OWN_LOAN' ? 'bill.loan.title' : 'bill.card.title')} onBack={props.onBack} />
      <div className="content">
        <div className="whocard">
          <span className="tile">
            <Icon name="bill" />
          </span>
          <span className="tx">
            <b>{biller.billerName}</b>
            <span>{props.masked}</span>
          </span>
        </div>
        <div className="caps grouphead">{t('bill.card.how')}</div>
        <div className="opts tight" role="radiogroup" aria-label={t('bill.card.how')}>
          {rows.map((r) => (
            <div key={r.id} className={pick === r.id ? 'opt on' : 'opt'}>
              <button type="button" role="radio" aria-checked={pick === r.id} className="optmain" onClick={() => setPick(r.id)}>
                <span className={pick === r.id ? 'radio on' : 'radio'}>{pick === r.id ? <Icon name="check" /> : null}</span>
                <span className="tx">
                  <b>{r.title}</b>
                  {r.sub ? <small>{r.sub}</small> : null}
                </span>
                {r.money ? <span className="r">{formatMoney(r.money)}</span> : null}
              </button>
            </div>
          ))}
        </div>
      </div>
      <Dock>
        <button type="button" className="btn primary" onClick={() => props.onChoose(chosen?.money ?? null)}>
          {t('common.continue')}
        </button>
      </Dock>
    </div>
  );
}

function ReviewStep(props: {
  biller: Biller;
  from: Account;
  many: boolean;
  amount: Money;
  masked: string;
  refLabel: string;
  reference: string;
  schedule: Schedule;
  intentKey: string | null;
  intentDay: string | null;
  onKey: (k: string, day: string) => void;
  onPickSource: () => void;
  onBack: () => void;
  onAccepted: (paymentId: string) => void;
}) {
  const { biller, from, amount, schedule } = props;
  const create = useCreatePayment();
  const later = isLater(schedule);
  const attempt = useAttempt(later ? 'schedule' : 'payment');
  const review = useReviewDay({ key: props.intentKey, day: props.intentDay });
  const day = firstDayOf(schedule, review.day) ?? undefined;

  const send = () => {
    // The day "now" stands for was fixed when Review opened; if the bank's day has moved on, show it again and send nothing.
    if (!review.allow(schedule)) return;
    const key = props.intentKey ?? crypto.randomUUID();
    props.onKey(key, review.day);
    attempt.clear();
    create.mutate(
      {
        idempotencyKey: key,
        body: { type: 'BILL', fromAccountId: from.accountId, amount, billerCode: biller.billerCode, billReference: props.reference, ...scheduleFields(schedule, review.day) },
      },
      {
        onSuccess: (a) => props.onAccepted(a.paymentId),
        onError: (e) => attempt.fail(e),
      },
    );
  };

  return (
    <div className="view">
      <AppBar title={t('acct.review')} onBack={props.onBack} />
      <div className="content">
        <div className="caps">{t(later ? 'bill.review.scheduling' : 'bill.review.paying')}</div>
        <MoneyDisplay money={amount} className="big disp" />
        <dl className="panelcard oc-body" style={{ padding: '4px 16px', marginTop: 20 }}>
          <Row k={t('sched.to')} v={biller.billerName} />
          <Row k={props.refLabel} v={props.masked} />
          <SourceRow account={from} many={props.many} onPick={props.onPickSource} />
          <Row k={t('bill.row.when')} v={day ? formatDate(day, schedule.repeat === 'YEARLY') : t('sched.today')} />
          {schedule.repeat !== 'none' ? <Row k={t('bill.row.repeats')} v={repeatLine(schedule)} /> : null}
          <Row k={t('bill.row.fee')} v={t('bill.row.none')} />
        </dl>
        {review.moved ? <p className="hint" role="status">{t('sched.dayMoved')}</p> : null}
        {later ? (
          <p className="sline">
            <Icon name="shield" />
            <span>{t('sched.shift')}</span>
          </p>
        ) : null}
        {day ? <AlreadyScheduled to={{ biller }} amount={amount} day={day} /> : null}
        <FailureLine notice={attempt.notice} />
      </div>
      <Dock>
        <button type="button" className="btn primary" disabled={create.isPending || attempt.waiting} onClick={send}>
          {create.isPending ? t('bill.working') : attempt.notice?.tone === 'wait' ? t('common.retry') : t(later ? 'bill.schedule' : 'bill.pay', { amount: formatMoney(amount) })}
        </button>
      </Dock>
    </div>
  );
}
