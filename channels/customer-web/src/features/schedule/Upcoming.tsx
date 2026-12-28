import { StaleNote } from '../../components/StaleNote';
import { useRef, useState, type ReactNode } from 'react';
import { ApiError, isTooMany, isUnknown } from '../../api/client';
import { useCancelScheduled, useChangePlanAmount, useListedScheduled, useOnceScheduled, usePlanAction, useScheduledStatus, useSkipTries, useStandingInstructions, type OnceScheduled } from '../../api/scheduledApi';
import type { Account, Money, StandingInstruction } from '../../api/types';
import { AmountFigure, AmountKeys } from '../../components/AmountPad';
import { AppBar, Dock, ErrorBanner } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { MoneyDisplay, MoneyInline } from '../../components/Money';
import { Outcome } from '../../components/Outcome';
import { t } from '../../i18n';
import { formatMoney, parseAmountInput, toAmountInput } from '../../money';
import { dailyLimitOf } from '../../api/types';
import { Row } from '../payacct/Sent';
import { FailureLine } from '../payacct/FailureLine';
import { useAttempt, type Attempt } from '../payacct/useAttempt';
import { ConfirmItsYou } from '../stepup/ConfirmItsYou';
import { dateTile, formatDate, todayIso } from './schedule';
import { isYearly, planLine, planRhythm } from './plan';
import { planTail, usePlanName } from './planName';

type Sel = { kind: 'plan'; id: string } | { kind: 'once'; entry: OnceScheduled };
type Screen = { name: 'list' } | { name: 'detail'; sel: Sel } | { name: 'stopped'; who: string; dueToday: boolean } | { name: 'cancelled'; who: string };

interface Props {
  accounts: ReadonlyArray<Account>;
  onPayAccount: () => void;
  onPayBill: () => void;
  onExit: () => void;
}

/** Upcoming payments: repeating plans and single payments, from the server. */
export function Upcoming({ accounts, onPayAccount, onPayBill, onExit }: Props) {
  const [screen, setScreen] = useState<Screen>({ name: 'list' });
  const toList = () => setScreen({ name: 'list' });
  switch (screen.name) {
    case 'list':
      return <UpcomingList onOpen={(sel) => setScreen({ name: 'detail', sel })} onPayAccount={onPayAccount} onPayBill={onPayBill} onBack={onExit} />;
    case 'detail':
      return screen.sel.kind === 'plan' ? (
        <PlanDetail id={screen.sel.id} onBack={toList} onStopped={(who, dueToday) => setScreen({ name: 'stopped', who, dueToday })} />
      ) : (
        <OnceDetail entry={screen.sel.entry} accounts={accounts} onBack={toList} onCancelled={(who) => setScreen({ name: 'cancelled', who })} onExit={onExit} />
      );
    case 'stopped':
      return (
        <Outcome
          kicker={t('up.stopped.kicker')}
          icon="info"
          title={t('up.stopped.title')}
          sub={t(screen.dueToday ? 'up.stop.today' : 'up.stopped.sub')}
          rows={[
            [t('up.row.to'), screen.who],
            ...(screen.dueToday ? [] : ([[t('up.row.money'), t('up.row.notMoved')]] as const)),
          ]}
          dock={<ResultDock onList={toList} onDone={onExit} />}
        />
      );
    case 'cancelled':
      return (
        <Outcome
          kicker={t('up.cancelled.kicker')}
          icon="info"
          title={t('up.cancelled.title')}
          sub={t('up.cancelled.sub')}
          rows={[
            [t('up.row.to'), screen.who],
            [t('up.row.money'), t('up.row.notMoved')],
          ]}
          dock={<ResultDock onList={toList} onDone={onExit} />}
        />
      );
  }
}

function ResultDock({ onList, onDone }: { onList: () => void; onDone: () => void }) {
  return (
    <>
      <button type="button" className="btn primary" onClick={onList}>
        {t('sched.booked.see')}
      </button>
      <button type="button" className="btn quiet" onClick={onDone}>
        {t('common.done')}
      </button>
    </>
  );
}

function DateTile({ iso, yearly }: { iso: string; yearly?: boolean | undefined }) {
  const [month, day, year] = dateTile(iso, yearly);
  return (
    <span className={year ? 'dtile tall' : 'dtile'} aria-hidden="true">
      <small>{month}</small>
      <b>{day}</b>
      {year ? <small className="y">{year}</small> : null}
    </span>
  );
}

function UpRow(props: { iso: string; title: string; sub: string; amount: Money; yearly?: boolean; onOpen: () => void }) {
  return (
    <li>
      <button type="button" className="arow open" onClick={props.onOpen}>
        <DateTile iso={props.iso} yearly={props.yearly} />
        <span className="who">
          {props.title}
          <small>{props.sub}</small>
        </span>
        <span className="amt">
          <MoneyInline money={props.amount} />
        </span>
        <span className="sr-only">{formatDate(props.iso, props.yearly)}</span>
        <Icon name="chev" />
      </button>
    </li>
  );
}

/** The two payments that can wait for a later day. */
function PayDock({ onPayAccount, onPayBill, first }: { onPayAccount: () => void; onPayBill: () => void; first: 'primary' | 'outline' }) {
  return (
    <Dock>
      <button type="button" className={`btn ${first}`} onClick={onPayAccount}>
        {t('up.payAccount')}
      </button>
      <button type="button" className="btn quiet" onClick={onPayBill}>
        {t('up.payBill')}
      </button>
    </Dock>
  );
}

function UpcomingList({ onOpen, onPayAccount, onPayBill, onBack }: { onOpen: (s: Sel) => void; onPayAccount: () => void; onPayBill: () => void; onBack: () => void }) {
  const plans = useStandingInstructions();
  const listed = useListedScheduled();
  const once = useOnceScheduled();
  const nameOf = usePlanName();
  const active = (plans.data ?? []).filter((p) => p.status === 'ACTIVE' && p.nextRun);
  const waiting = listed.data ?? [];
  // Made in this visit and no longer waiting: how it went is still shown.
  const past = (once.data ?? []).filter((o) => !waiting.some((w) => w.paymentId === o.paymentId));

  if (plans.isLoadingError || listed.isLoadingError) {
    return (
      <div className="view">
        <AppBar title={t('up.title')} onBack={onBack} />
        <div className="content">
          <ErrorBanner>{t('up.loadFail')}</ErrorBanner>
          <button type="button" className="btn quiet" onClick={() => { void plans.refetch(); void listed.refetch(); }}>
            {t('common.retry')}
          </button>
        </div>
      </div>
    );
  }
  if (plans.isPending || listed.isPending) {
    return (
      <div className="view">
        <AppBar title={t('up.title')} onBack={onBack} />
        <div className="content">
          <div className="skeleton skelrow" aria-label={t('common.loading')} />
        </div>
      </div>
    );
  }
  if (!active.length && !waiting.length && !past.length) {
    return (
      <div className="view">
        <AppBar title={t('up.title')} onBack={onBack} />
        <div className="content">
          <StaleNote of={[plans]} />
          <div className="emptyst">
            <span className="tile">
              <Icon name="clock" />
            </span>
            <h2>{t('up.empty.title')}</h2>
            <p>{t('up.empty.body')}</p>
          </div>
        </div>
        <PayDock first="primary" onPayAccount={onPayAccount} onPayBill={onPayBill} />
      </div>
    );
  }
  const rows: Array<{ iso: string; node: ReactNode }> = [
    ...active.map((p) => ({
      iso: p.nextRun as string,
      node: <UpRow key={`p-${p.instructionId}`} iso={p.nextRun as string} title={nameOf(p)} sub={[planTail(p), planLine(p)].filter(Boolean).join(' · ')} yearly={isYearly(p)} amount={p.amount} onOpen={() => onOpen({ kind: 'plan', id: p.instructionId })} />,
    })),
    ...waiting.map((o) => ({ iso: o.day, node: <UpRow key={`o-${o.paymentId}`} iso={o.day} title={o.who} sub={t('sched.checkDay')} amount={o.amount} onOpen={() => onOpen({ kind: 'once', entry: o })} /> })),
    ...past.map((o) => ({ iso: o.day, node: <OnceRow key={`o-${o.paymentId}`} entry={o} onOpen={() => onOpen({ kind: 'once', entry: o })} /> })),
  ].sort((a, b) => a.iso.localeCompare(b.iso));
  return (
    <div className="view">
      <AppBar title={t('up.title')} onBack={onBack} />
      <div className="content">
        <StaleNote of={[plans]} />
        <h2 className="pagetitle">{t('up.line1')}</h2>
        <p className="pagesub">{t('up.line2')}</p>
        <ul className="arows">{rows.map((r) => r.node)}</ul>
      </div>
      <PayDock first="outline" onPayAccount={onPayAccount} onPayBill={onPayBill} />
    </div>
  );
}

/** A single payment made in this visit that the bank no longer lists as waiting. One the customer cancelled is no longer upcoming and does not show. */
function OnceRow({ entry, onOpen }: { entry: OnceScheduled; onOpen: () => void }) {
  const q = useScheduledStatus(entry.paymentId);
  if (q.data?.status === 'REJECTED' && q.data.reasonCode === 'SCHEDULE_CANCELLED') return null;
  const sub = q.data?.status === 'REJECTED' ? t('up.day.kicker') : q.data?.status === 'COMPLETED' ? t('up.day.sent.kicker') : t('sched.checkDay');
  return <UpRow iso={entry.day} title={entry.who} sub={sub} amount={entry.amount} onOpen={onOpen} />;
}

/** The sheet that asks once more before something that cannot be undone. It sits where the dock sits. */
function ConfirmSheet(props: { id: string; title: string; body: string; doLabel: string; keepLabel: string; pending: boolean; attempt: Attempt; onDo: () => void; onKeep: () => void }) {
  return (
    <div className="dupsheet" role="dialog" aria-modal="true" aria-labelledby={props.id}>
      <span className="grab" aria-hidden="true" />
      <h2 id={props.id}>{props.title}</h2>
      <p>{props.body}</p>
      <FailureLine notice={props.attempt.notice} />
      <button type="button" className="btn primary" disabled={props.pending || props.attempt.waiting} onClick={props.onDo}>
        {props.pending ? t('up.working') : props.doLabel}
      </button>
      <button type="button" className="btn quiet" disabled={props.pending} onClick={props.onKeep}>
        {props.keepLabel}
      </button>
    </div>
  );
}

/** Words for a refusal; the shared ones cover a wait and an unknown result. */
const refusal = (e: unknown): string => (e instanceof ApiError && e.problem.status === 409 ? t('up.conflict') : t('up.actionFail'));

function PlanDetail({ id, onBack, onStopped }: { id: string; onBack: () => void; onStopped: (who: string, dueToday: boolean) => void }) {
  const plans = useStandingInstructions();
  const nameOf = usePlanName();
  const skip = usePlanAction('skip');
  const stop = usePlanAction('stop');
  // The skip sheet holds the date it was opened for: reading the plans again must not turn it into a skip of the next one.
  const [sheet, setSheet] = useState<null | { what: 'skip'; date: string } | { what: 'stop'; date: string }>(null);
  const skipping = useAttempt('change');
  const stopping = useAttempt('change');
  const tries = useSkipTries();
  const asked = useRef<string | null>(null);
  const [note, setNote] = useState<{ words: string; icon: 'check' | 'info' } | null>(null);
  const [editing, setEditing] = useState(false);
  const stopKey = useRef(crypto.randomUUID());
  const plan = plans.data?.find((p) => p.instructionId === id);
  if (!plan) {
    return (
      <div className="view">
        <AppBar title={t('up.plan.title')} onBack={onBack} />
        <div className="content">{plans.isPending ? <div className="skeleton skelrow" aria-label={t('common.loading')} /> : <ErrorBanner>{t('up.conflict')}</ErrorBanner>}</div>
      </div>
    );
  }
  const name = nameOf(plan);
  const live = plan.status === 'ACTIVE' && !!plan.nextRun;
  const next = plan.nextRun;
  const dayOf = (iso: string) => formatDate(iso, isYearly(plan));

  if (editing && live) {
    return (
      <PlanAmount
        plan={plan}
        who={name}
        onBack={() => setEditing(false)}
        onSaved={(amount, after) => {
          setEditing(false);
          // The payment that was next when the customer started has gone out meanwhile, with the old amount.
          const started = (after.nextOccurrence ?? 0) > (plan.nextOccurrence ?? 0) && after.nextRun;
          setNote({ words: started ? t('up.amount.doneFrom', { amount: formatMoney(amount), date: dayOf(started) }) : t('up.amount.done', { amount: formatMoney(amount) }), icon: 'check' });
        }}
      />
    );
  }

  const openSkip = (date: string) => {
    if (asked.current === date) skipping.clear();
    else skipping.fresh();
    asked.current = date;
    tries.of(id, date, plan.nextOccurrence);
    setNote(null);
    setSheet({ what: 'skip', date });
  };
  // The plan has moved past the date on the sheet. Only a try with no answer may still go again, and only while its date is
  // ahead: its key can bring back that answer. For any other try there is nothing left to skip.
  const lost = sheet?.what === 'skip' && tries.of(id, sheet.date).lost;
  const moved = sheet?.what === 'skip' && next !== sheet.date && !skip.isPending && (!lost || sheet.date <= todayIso());
  const movedNote = moved ? [lost ? t('up.skip.unsure') : '', next ? t('up.skip.moved', { date: dayOf(next) }) : ''].filter(Boolean).join(' ') : '';

  const doSkip = (date: string) => {
    skipping.clear();
    const { key, occurrence } = tries.of(id, date);
    skip.mutate(
      { instructionId: id, idempotencyKey: key, occurrence },
      {
        onSuccess: (after) => {
          tries.setLost(id, date, false);
          setSheet(null);
          if (after.cancelledOccurrence) setNote({ words: after.nextRun ? t('up.skip.done', { date: dayOf(after.nextRun) }) : t('up.skip.doneLast'), icon: 'check' });
          else setNote({ words: [t('up.skip.started', { date: dayOf(date) }), after.nextRun ? t('up.skip.moved', { date: dayOf(after.nextRun) }) : ''].filter(Boolean).join(' '), icon: 'info' });
        },
        onError: (e) => {
          if (isUnknown(e)) tries.setLost(id, date, true);
          else if (e instanceof ApiError && !isTooMany(e)) tries.setLost(id, date, false);
          skipping.fail(e, refusal(e));
        },
      },
    );
  };
  // Stopping does not call back a payment that has started. The answer names a first payment it cancelled; for a later one it says
  // nothing either way, so then the day is all there is to go by.
  const doStop = (date: string) => {
    stopping.clear();
    stop.mutate(
      { instructionId: id, idempotencyKey: stopKey.current },
      { onSuccess: (after) => onStopped(name, !after.cancelledOccurrence && date <= todayIso()), onError: (e) => stopping.fail(e, refusal(e)) },
    );
  };

  return (
    <div className="view">
      <AppBar title={t('up.plan.title')} onBack={onBack} />
      <div className="content">
        <div className="paycard">
          <div className="who">
            {name}
            <small>{[planTail(plan), planLine(plan)].filter(Boolean).join(' · ')}</small>
          </div>
          <div className="a">
            <MoneyInline money={plan.amount} />
          </div>
        </div>
        {note || movedNote ? (
          <p className="sline" role="status">
            <Icon name={note?.icon ?? 'info'} />
            <span>{note?.words ?? movedNote}</span>
          </p>
        ) : null}
        {live && next ? (
          <>
            <div className="caps grouphead">{t('up.plan.nextHead')}</div>
            <ul className="arows">
              <li className="arow">
                <DateTile iso={next} yearly={isYearly(plan)} />
                <span className="who">
                  {dayOf(next)}
                </span>
                <span className="amt">
                  <MoneyInline money={plan.amount} />
                </span>
              </li>
            </ul>
            <div className="panelcard actions">
              <button type="button" className="lrow" onClick={() => openSkip(next)}>
                <span className="tile">
                  <Icon name="send" />
                </span>
                <span className="tx">
                  <b>{t('up.plan.skip', { date: dayOf(next) })}</b>
                </span>
                <Icon name="chev" />
              </button>
              <button type="button" className="lrow" onClick={() => { setNote(null); setEditing(true); }}>
                <span className="tile">
                  <Icon name="swap" />
                </span>
                <span className="tx">
                  <b>{t('up.plan.change')}</b>
                  <span>{t('up.plan.changeSub')}</span>
                </span>
                <Icon name="chev" />
              </button>
              <button type="button" className="lrow" onClick={() => { stopping.fresh(); setNote(null); setSheet({ what: 'stop', date: next }); }}>
                <span className="tile">
                  <Icon name="x" />
                </span>
                <span className="tx">
                  <b>{t('up.plan.stop')}</b>
                </span>
                <Icon name="chev" />
              </button>
            </div>
          </>
        ) : (
          <p className="hint">{t(plan.status === 'COMPLETED' ? 'up.complete' : 'up.stopped')}</p>
        )}
      </div>
      {sheet?.what === 'skip' && !moved ? (
        <ConfirmSheet id="skip-h" title={t('up.skip.title', { date: dayOf(sheet.date) })} body={t('up.skip.body')} doLabel={t('up.skip.do')} keepLabel={t('up.skip.keep')} pending={skip.isPending} attempt={skipping} onDo={() => doSkip(sheet.date)} onKeep={() => setSheet(null)} />
      ) : sheet?.what === 'stop' ? (
        <ConfirmSheet id="stop-h" title={t('up.stop.title')} body={`${t('up.stop.which', { amount: formatMoney(plan.amount), rhythm: planRhythm(plan).toLowerCase(), name })} ${t(sheet.date <= todayIso() ? 'up.stop.today' : 'up.stop.after')}`} doLabel={t('up.stop.do')} keepLabel={t('up.stop.keep')} pending={stop.isPending} attempt={stopping} onDo={() => doStop(sheet.date)} onKeep={() => setSheet(null)} />
      ) : null}
    </div>
  );
}

/** A new amount for the payments still to come. Lowering is saved at once; the bank asks for a confirmation to raise it (D-122). */
function PlanAmount({ plan, who, onBack, onSaved }: { plan: StandingInstruction; who: string; onBack: () => void; onSaved: (amount: Money, after: StandingInstruction) => void }) {
  const { currency } = plan.amount;
  const [text, setText] = useState(toAmountInput(plan.amount));
  const [confirming, setConfirming] = useState(false);
  const change = useChangePlanAmount();
  const attempt = useAttempt('change');
  const key = useRef(crypto.randomUUID());
  const minor = parseAmountInput(text, currency);
  const amount = minor === null ? null : { currency, amountMinor: minor };

  const save = () => {
    if (!amount) return;
    if (amount.amountMinor > plan.amount.amountMinor) return setConfirming(true);
    attempt.clear();
    change.mutate(
      { instructionId: plan.instructionId, amount, idempotencyKey: key.current },
      {
        onSuccess: (after) => onSaved(amount, after),
        onError: (e) => {
          // The plan's amount was lowered elsewhere in the meantime, so this one now raises it.
          if (e.code === 'STEP_UP_REQUIRED') setConfirming(true);
          else attempt.fail(e, refusal(e));
        },
      },
    );
  };

  if (confirming && amount) {
    return (
      <ConfirmItsYou
        action="STANDING_INSTRUCTION_AMOUNT_RAISE"
        line={t('up.amount.raise', { amount: formatMoney(amount) })}
        binding={{ instructionId: plan.instructionId, currency, amountMinor: String(amount.amountMinor) }}
        onToken={async (stepUpToken, idempotencyKey) => {
          onSaved(amount, await change.mutateAsync({ instructionId: plan.instructionId, amount, idempotencyKey, stepUpToken }));
        }}
        onCancel={() => setConfirming(false)}
      />
    );
  }
  return (
    <div className="view">
      <AppBar title={t('up.plan.change')} onBack={onBack} />
      <div className="content amountwrap lined">
        <div className="who">
          <div className="caps">{t('sched.to')}</div>
          <div className="n">{who}</div>
        </div>
        <div className="caps amtlabel">{t('up.amount.caps')}</div>
        <AmountFigure text={text} currency={currency} />
        <p className="hint">{t('up.amount.now', { amount: formatMoney(plan.amount) })}</p>
        <FailureLine notice={attempt.notice} />
        <AmountKeys
          text={text}
          currency={currency}
          onChange={(v) => {
            setText(v);
            key.current = crypto.randomUUID();
            attempt.fresh();
          }}
        />
      </div>
      <Dock>
        <button type="button" className="btn primary" disabled={!amount || amount.amountMinor === plan.amount.amountMinor || change.isPending || attempt.waiting} onClick={save}>
          {change.isPending ? t('up.working') : t('up.amount.save')}
        </button>
      </Dock>
    </div>
  );
}

function OnceDetail({ entry, accounts, onBack, onCancelled, onExit }: { entry: OnceScheduled; accounts: ReadonlyArray<Account>; onBack: () => void; onCancelled: (who: string) => void; onExit: () => void }) {
  const id = entry.paymentId;
  const q = useScheduledStatus(id);
  const cancel = useCancelScheduled();
  const [sheet, setSheet] = useState(false);
  const attempt = useAttempt('change');
  const key = useRef(crypto.randomUUID());
  const status = q.data;
  const from = accounts.find((a) => a.accountId === status?.fromAccountId);

  if (status?.status === 'REJECTED') {
    const limit = dailyLimitOf(status);
    const why =
      status.reasonCode === 'LIMIT_EXCEEDED'
        ? limit
          ? t('up.day.limit', { limit: formatMoney(limit.daily) })
          : t('up.day.limitNoFigure')
        : status.reasonCode === 'PER_PAYMENT_LIMIT_EXCEEDED'
          ? limit?.perPayment
            ? t('up.day.one', { limit: formatMoney(limit.perPayment) })
            : t('up.day.oneNoFigure')
          : status.reasonCode === 'INSUFFICIENT_FUNDS'
            ? t('up.day.funds')
            : t('up.day.other');
    return (
      <Outcome
        kicker={t('up.day.kicker')}
        icon="info"
        title={t('up.day.title')}
        sub={why}
        rows={[
          [t('up.day.payment'), `${formatMoney(entry.amount)} · ${entry.who}`],
          [t('up.day.planned'), formatDate(entry.day)],
          [t('up.row.money'), t('up.row.notMoved')],
        ]}
        dock={
          <button type="button" className="btn primary" onClick={onExit}>
            {t('up.day.done')}
          </button>
        }
      />
    );
  }
  if (status?.status === 'COMPLETED') {
    return (
      <Outcome
        kicker={t('up.day.sent.kicker')}
        title={entry.who}
        sub={t('up.day.sent.sub')}
        amount={entry.amount}
        rows={[
          [t('up.day.planned'), formatDate(entry.day)],
          [t('up.day.checked'), t('up.day.checkedToday')],
        ]}
        dock={
          <button type="button" className="btn primary" onClick={onExit}>
            {t('up.day.done')}
          </button>
        }
      />
    );
  }

  const doCancel = () => {
    attempt.clear();
    cancel.mutate(
      { paymentId: id, idempotencyKey: key.current },
      { onSuccess: () => onCancelled(entry.who), onError: (e) => attempt.fail(e, refusal(e)) },
    );
  };
  return (
    <div className="view">
      <AppBar title={t('up.once.title')} onBack={onBack} />
      <div className="content">
        <div className="paycard">
          <div className="who">
            {entry.who}
            <small>{formatDate(entry.day)}</small>
          </div>
          <div className="a">
            <MoneyDisplay money={entry.amount} />
          </div>
        </div>
        <dl className="panelcard" style={{ padding: '4px 16px', marginTop: 16 }}>
          {from ? <Row k={t('up.row.from')} v={`${from.name} ••• ${from.maskedNumber}`} /> : null}
          <Row k={t('up.row.when')} v={formatDate(entry.day)} />
          <Row k={t('up.row.repeats')} v={t('up.row.no')} />
        </dl>
        <p className="sline">
          <Icon name="shield" />
          <span>{t('sched.checkDay')}</span>
        </p>
      </div>
      {sheet ? (
        <ConfirmSheet id="cancel-h" title={t('up.cancel.title')} body={t('up.cancel.body', { name: entry.who, date: formatDate(entry.day) })} doLabel={t('up.cancel.do')} keepLabel={t('up.cancel.keep')} pending={cancel.isPending} attempt={attempt} onDo={doCancel} onKeep={() => setSheet(false)} />
      ) : (
        <Dock>
          <button type="button" className="btn outline" onClick={() => setSheet(true)}>
            {t('up.once.cancel')}
          </button>
        </Dock>
      )}
    </div>
  );
}
