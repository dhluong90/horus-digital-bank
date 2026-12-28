import { StaleNote } from '../../components/StaleNote';
import { useRef, useState, type ReactNode } from 'react';
import { ApiError, isTooMany, isUnknown } from '../../api/client';
import { useBillers } from '../../api/billsApi';
import { useCancelScheduled, useOnceScheduled, usePlanAction, useScheduledStatus, useSkipTries, useStandingInstructions, type OnceScheduled } from '../../api/scheduledApi';
import type { Account, Money, StandingInstruction } from '../../api/types';
import { AppBar, Dock, ErrorBanner } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { MoneyDisplay, MoneyInline } from '../../components/Money';
import { Outcome } from '../../components/Outcome';
import { t } from '../../i18n';
import { formatMoney } from '../../money';
import { dailyLimitOf } from '../../api/types';
import { Row } from '../payacct/Sent';
import { FailureLine } from '../payacct/FailureLine';
import { useAttempt, type Attempt } from '../payacct/useAttempt';
import { dateTile, formatDate, todayIso } from './schedule';
import { planLine } from './plan';

type Sel = { kind: 'plan'; id: string } | { kind: 'once'; id: string };
type Screen = { name: 'list' } | { name: 'detail'; sel: Sel } | { name: 'stopped'; who: string } | { name: 'cancelled'; who: string };

interface Props {
  accounts: ReadonlyArray<Account>;
  onPay: () => void;
  onExit: () => void;
}

/** Upcoming payments: repeating plans from the server, and single payments scheduled in this visit. */
export function Upcoming({ accounts, onPay, onExit }: Props) {
  const [screen, setScreen] = useState<Screen>({ name: 'list' });
  const toList = () => setScreen({ name: 'list' });
  switch (screen.name) {
    case 'list':
      return <UpcomingList onOpen={(sel) => setScreen({ name: 'detail', sel })} onPay={onPay} onBack={onExit} />;
    case 'detail':
      return screen.sel.kind === 'plan' ? (
        <PlanDetail id={screen.sel.id} onBack={toList} onStopped={(who) => setScreen({ name: 'stopped', who })} />
      ) : (
        <OnceDetail id={screen.sel.id} accounts={accounts} onBack={toList} onCancelled={(who) => setScreen({ name: 'cancelled', who })} onExit={onExit} />
      );
    case 'stopped':
      return (
        <Outcome
          kicker={t('up.stopped.kicker')}
          icon="info"
          title={t('up.stopped.title')}
          sub={t('up.stopped.sub')}
          rows={[
            [t('up.row.to'), screen.who],
            [t('up.row.money'), t('up.row.notMoved')],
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

/** The plan's payee as a name: a biller's code becomes its name, an account stays the masked label the server sent. */
function usePlanName() {
  const billers = useBillers();
  return (p: StandingInstruction) => billers.data?.find((b) => b.billerCode === p.payeeLabel)?.billerName ?? p.payeeLabel ?? p.reference ?? '';
}

function DateTile({ iso, muted }: { iso: string; muted?: boolean }) {
  const [month, day] = dateTile(iso);
  return (
    <span className={muted ? 'dtile grey' : 'dtile'} aria-hidden="true">
      <small>{month}</small>
      <b>{day}</b>
    </span>
  );
}

function UpRow(props: { iso: string; title: string; sub: string; amount: Money; onOpen: () => void }) {
  return (
    <li>
      <button type="button" className="arow" onClick={props.onOpen}>
        <DateTile iso={props.iso} />
        <span className="who">
          {props.title}
          <small>{props.sub}</small>
        </span>
        <span className="amt">
          <MoneyInline money={props.amount} />
        </span>
      </button>
    </li>
  );
}

function UpcomingList({ onOpen, onPay, onBack }: { onOpen: (s: Sel) => void; onPay: () => void; onBack: () => void }) {
  const plans = useStandingInstructions();
  const once = useOnceScheduled();
  const nameOf = usePlanName();
  const active = (plans.data ?? []).filter((p) => p.status === 'ACTIVE' && p.nextRun);
  const singles = once.data ?? [];

  if (plans.isLoadingError) {
    return (
      <div className="view">
        <AppBar title={t('up.title')} onBack={onBack} />
        <div className="content">
          <ErrorBanner>{t('up.loadFail')}</ErrorBanner>
          <button type="button" className="btn quiet" onClick={() => void plans.refetch()}>
            {t('common.retry')}
          </button>
        </div>
      </div>
    );
  }
  if (plans.isPending) {
    return (
      <div className="view">
        <AppBar title={t('up.title')} onBack={onBack} />
        <div className="content">
          <div className="skeleton skelrow" aria-label={t('common.loading')} />
        </div>
      </div>
    );
  }
  if (!active.length && !singles.length) {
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
        <Dock>
          <button type="button" className="btn primary" onClick={onPay}>
            {t('up.empty.action')}
          </button>
        </Dock>
      </div>
    );
  }
  const rows: Array<{ iso: string; node: ReactNode }> = [
    ...active.map((p) => ({
      iso: p.nextRun as string,
      node: <UpRow key={`p-${p.instructionId}`} iso={p.nextRun as string} title={nameOf(p)} sub={planLine(p)} amount={p.amount} onOpen={() => onOpen({ kind: 'plan', id: p.instructionId })} />,
    })),
    ...singles.map((o) => ({ iso: o.scheduledFor, node: <OnceRow key={`o-${o.paymentId}`} entry={o} onOpen={() => onOpen({ kind: 'once', id: o.paymentId })} /> })),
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
      <Dock>
        <button type="button" className="btn outline" onClick={onPay}>
          {t('up.schedule')}
        </button>
      </Dock>
    </div>
  );
}

/** A single scheduled payment of this visit. One the customer cancelled is no longer upcoming and does not show. */
function OnceRow({ entry, onOpen }: { entry: OnceScheduled; onOpen: () => void }) {
  const q = useScheduledStatus(entry.paymentId);
  if (q.data?.status === 'REJECTED' && q.data.reasonCode === 'SCHEDULE_CANCELLED') return null;
  const sub = q.data?.status === 'REJECTED' ? t('up.day.kicker') : q.data?.status === 'COMPLETED' ? t('up.day.sent.kicker') : t('sched.checkDay');
  return <UpRow iso={entry.scheduledFor} title={entry.who} sub={sub} amount={entry.amount} onOpen={onOpen} />;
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

function PlanDetail({ id, onBack, onStopped }: { id: string; onBack: () => void; onStopped: (who: string) => void }) {
  const plans = useStandingInstructions();
  const nameOf = usePlanName();
  const skip = usePlanAction('skip');
  const stop = usePlanAction('stop');
  // The skip sheet holds the date it was opened for: reading the plans again must not turn it into a skip of the next one.
  const [sheet, setSheet] = useState<null | { what: 'skip'; date: string } | { what: 'stop' }>(null);
  const skipping = useAttempt('change');
  const stopping = useAttempt('change');
  const tries = useSkipTries();
  const asked = useRef<string | null>(null);
  const [note, setNote] = useState<string | null>(null);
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

  const openSkip = (date: string) => {
    if (asked.current === date) skipping.clear();
    else skipping.fresh();
    asked.current = date;
    tries.of(id, date);
    setNote(null);
    setSheet({ what: 'skip', date });
  };
  // The plan has moved past the date on the sheet. Only a try with no answer may still go again, and only while its date is
  // ahead: its key can bring back that answer. Any other try would skip the next payment instead.
  const lost = sheet?.what === 'skip' && tries.of(id, sheet.date).lost;
  const moved = sheet?.what === 'skip' && next !== sheet.date && !skip.isPending && (!lost || sheet.date <= todayIso());
  const movedNote = moved ? [lost ? t('up.skip.unsure') : '', next ? t('up.skip.moved', { date: formatDate(next) }) : ''].filter(Boolean).join(' ') : '';

  const doSkip = (date: string) => {
    skipping.clear();
    skip.mutate(
      { instructionId: id, idempotencyKey: tries.of(id, date).key },
      {
        onSuccess: (after) => {
          tries.setLost(id, date, false);
          setSheet(null);
          setNote(after.nextRun ? t('up.skip.done', { date: formatDate(after.nextRun) }) : t('up.skip.doneLast'));
        },
        onError: (e) => {
          if (isUnknown(e)) tries.setLost(id, date, true);
          else if (e instanceof ApiError && !isTooMany(e)) tries.setLost(id, date, false);
          skipping.fail(e, refusal(e));
        },
      },
    );
  };
  const doStop = () => {
    stopping.clear();
    stop.mutate(
      { instructionId: id, idempotencyKey: stopKey.current },
      { onSuccess: () => onStopped(name), onError: (e) => stopping.fail(e, refusal(e)) },
    );
  };

  return (
    <div className="view">
      <AppBar title={t('up.plan.title')} onBack={onBack} />
      <div className="content">
        <div className="paycard">
          <div className="who">
            {name}
            <small>{planLine(plan)}</small>
          </div>
          <div className="a">
            <MoneyInline money={plan.amount} />
          </div>
        </div>
        {note || movedNote ? (
          <p className="sline" role="status">
            <Icon name={note ? 'check' : 'info'} />
            <span>{note ?? movedNote}</span>
          </p>
        ) : null}
        {live && next ? (
          <>
            <div className="caps grouphead">{t('up.plan.nextHead')}</div>
            <ul className="arows">
              <li className="arow">
                <DateTile iso={next} />
                <span className="who">
                  {formatDate(next)}
                  <small>{t('up.next')}</small>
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
                  <b>{t('up.plan.skip', { date: formatDate(next) })}</b>
                </span>
                <Icon name="chev" />
              </button>
              <button type="button" className="lrow" onClick={() => { stopping.fresh(); setNote(null); setSheet({ what: 'stop' }); }}>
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
        <ConfirmSheet id="skip-h" title={t('up.skip.title', { date: formatDate(sheet.date) })} body={t('up.skip.body')} doLabel={t('up.skip.do')} keepLabel={t('up.skip.keep')} pending={skip.isPending} attempt={skipping} onDo={() => doSkip(sheet.date)} onKeep={() => setSheet(null)} />
      ) : sheet?.what === 'stop' ? (
        <ConfirmSheet id="stop-h" title={t('up.stop.title', { name })} body={t('up.stop.body')} doLabel={t('up.stop.do')} keepLabel={t('up.stop.keep')} pending={stop.isPending} attempt={stopping} onDo={doStop} onKeep={() => setSheet(null)} />
      ) : null}
    </div>
  );
}

function OnceDetail({ id, accounts, onBack, onCancelled, onExit }: { id: string; accounts: ReadonlyArray<Account>; onBack: () => void; onCancelled: (who: string) => void; onExit: () => void }) {
  const once = useOnceScheduled();
  const entry = once.data?.find((o) => o.paymentId === id);
  const q = useScheduledStatus(id);
  const cancel = useCancelScheduled();
  const [sheet, setSheet] = useState(false);
  const attempt = useAttempt('change');
  const key = useRef(crypto.randomUUID());
  if (!entry) return null;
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
          [t('up.day.planned'), formatDate(entry.scheduledFor)],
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
          [t('up.day.planned'), formatDate(entry.scheduledFor)],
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
            <small>{formatDate(entry.scheduledFor)}</small>
          </div>
          <div className="a">
            <MoneyDisplay money={entry.amount} />
          </div>
        </div>
        <dl className="panelcard" style={{ padding: '4px 16px', marginTop: 16 }}>
          {from ? <Row k={t('up.row.from')} v={`${from.name} ••• ${from.maskedNumber}`} /> : null}
          <Row k={t('up.row.when')} v={formatDate(entry.scheduledFor)} />
          <Row k={t('up.row.repeats')} v={t('up.row.no')} />
        </dl>
        <p className="sline">
          <Icon name="shield" />
          <span>{t('sched.checkDay')}</span>
        </p>
      </div>
      {sheet ? (
        <ConfirmSheet id="cancel-h" title={t('up.cancel.title')} body={t('up.cancel.body', { name: entry.who, date: formatDate(entry.scheduledFor) })} doLabel={t('up.cancel.do')} keepLabel={t('up.cancel.keep')} pending={cancel.isPending} attempt={attempt} onDo={doCancel} onKeep={() => setSheet(false)} />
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
