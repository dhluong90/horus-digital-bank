import { useState } from 'react';
import { ApiError } from '../../api/client';
import { useSession } from '../../auth/AuthContext';
import { SCOPE } from '../../config';
import { Icon } from '../../components/Icon';
import { Link } from '../../components/Link';
import { Panes } from '../../components/Shell';
import { Blocked, Empty, FourEyes, Kv, LoadError, ProblemNote, Skeleton, Status, type Tone } from '../../components/parts';
import { t, type MessageKey } from '../../i18n';
import { personName, word } from '../../labels';
import { formatMoney } from '../../money';
import { formatDuration, formatWhen, secondsUntil } from '../../time';
import { canSend, needsReason, prepareBody } from './prepare';
import { auditDetail, hubSentence } from './words';
import { useIntentKey, useRepairAction, useRepairCase, useRepairCases, type PrepareRepair, type RepairCase } from '../../api/queries';

type Tab = 'all' | 'mine' | 'waiting';
const ACTIONS: readonly PrepareRepair['action'][] = ['RESOLVE_SETTLED', 'RESOLVE_FAILED', 'RELEASE', 'RAISE_MONEY_CASE'];
/** Dot and words for a case in the list. A lease that holds shows who and how long; an overdue case is red. */
function caseStatus(c: RepairCase): { tone: Tone; text: string } {
  if (c.ageing?.breached) return { tone: 'bad', text: t('repair.pastDeadline') };
  if (c.status === 'AWAITING_APPROVAL') return { tone: 'wait', text: t('repair.waitingCheck') };
  if (c.status === 'DONE') return { tone: 'ok', text: word('repair.outcome', c.outcome) };
  return { tone: 'wait', text: word('repair.reason', c.reasonCode) };
}

function leaseText(c: RepairCase, me: { subject: string }): string | null {
  if (!c.claimedBy || !c.leaseUntil) return null;
  const left = secondsUntil(c.leaseUntil);
  if (left <= 0) return t('repair.leaseLapsed');
  const who = personName(c.claimedBy, c.claimedByName, me);
  return c.claimedBy === me.subject ? t('repair.leaseYours', { time: formatDuration(left) }) : t('repair.leaseOther', { name: who, time: formatDuration(left) });
}

export function RepairScreen({ caseId }: { caseId: string | undefined }) {
  const me = useSession();
  const [tab, setTab] = useState<Tab>('all');
  const open = useRepairCases('OPEN');
  const waiting = useRepairCases('AWAITING_APPROVAL');
  const everyCase = [...(open.data?.data ?? []), ...(waiting.data?.data ?? [])];
  const cases = tab === 'waiting' ? (waiting.data?.data ?? []) : tab === 'all' ? everyCase : (open.data?.data ?? []);
  const shown = tab === 'mine' ? cases.filter((c) => c.claimedBy === me.subject) : cases;
  // A case that left the list (sent for approval, done) is still opened from the address.
  const selectedId = caseId ?? shown[0]?.caseId;
  const selected = shown.find((c) => c.caseId === selectedId) ?? (selectedId ? everyCase.find((c) => c.caseId === selectedId) : undefined);
  const loading = open.isLoading || waiting.isLoading;
  const error = open.error ?? waiting.error;

  // The API refused the queue: one plain Blocked page, no count and no tabs beside it (D-158).
  if (error instanceof ApiError && error.status === 403) {
    return (
      <Panes area="repair">
        <div className="card">
          <Blocked />
        </div>
      </Panes>
    );
  }

  const list = (
    <>
      <div className="phead">
        <h2>{t('repair.title')}</h2>
        <p>{(open.data?.data.length ?? 0) === 1 ? t('repair.countOne') : t('repair.count', { n: open.data?.data.length ?? 0 })}</p>
      </div>
      <div className="tabs" role="tablist" aria-label={t('repair.title')}>
        {(['all', 'mine', 'waiting'] as const).map((k) => (
          <button key={k} type="button" role="tab" aria-selected={tab === k} className={tab === k ? 'on' : ''} onClick={() => setTab(k)} data-testid={`tab-${k}`}>
            {t(`repair.tab.${k}` as MessageKey)}
          </button>
        ))}
      </div>
      {loading ? <Skeleton rows={3} /> : null}
      {error ? <LoadError error={error} /> : null}
      {!loading && !error && shown.length === 0 ? <Empty title={t('repair.emptyTitle')} text={t('repair.emptyText')} /> : null}
      {shown.map((c) => {
        const st = caseStatus(c);
        const lease = leaseText(c, me);
        return (
          <Link key={c.caseId} to={`/repair/${encodeURIComponent(c.caseId)}`} className={`row${selectedId === c.caseId ? ' on' : ''}`} data-testid="repair-row">
            <b>{c.paymentId}</b>
            <span className="a">{formatMoney(c.amount)}</span>
            <span className="sub">
              <Status tone={st.tone}>{st.text}</Status>
              <small>{lease ?? word('repair.kind', c.kind)}</small>
            </span>
          </Link>
        );
      })}
    </>
  );

  if (error) {
    return (
      <Panes area="repair" list={list} side={<div />}>
        <LoadError error={error} />
      </Panes>
    );
  }
  if (!selectedId) {
    return (
      <Panes area="repair" list={list} side={<div />}>
        {loading ? <Skeleton /> : <Empty title={t('repair.emptyTitle')} text={t('repair.emptyText')} />}
      </Panes>
    );
  }
  return <Case key={selectedId} caseId={selectedId} summary={selected} list={list} />;
}

function Case({ caseId, summary, list }: { caseId: string; summary: RepairCase | undefined; list: React.ReactNode }) {
  const me = useSession();
  const detail = useRepairCase(caseId);
  const act = useRepairAction();
  const intent = useIntentKey();
  const [choice, setChoice] = useState<PrepareRepair['action'] | null>(null);
  const [note, setNote] = useState('');
  const [reasonCode, setReasonCode] = useState('');
  const c = detail.data?.repairCase ?? summary;
  if (!c) {
    return (
      <Panes area="repair" list={list} side={<div />}>
        {detail.error ? <LoadError error={detail.error} /> : <Skeleton />}
      </Panes>
    );
  }
  const checks = detail.data?.hubChecks ?? [];
  const reasons = detail.data?.failedReasons ?? [];
  const latest = [...checks].sort((a, b) => b.checkedAt.localeCompare(a.checkedAt))[0];
  const isMaker = me.scopes.has(SCOPE.make);
  const isChecker = me.scopes.has(SCOPE.check);
  const mineLease = c.claimedBy === me.subject && c.leaseUntil !== undefined && secondsUntil(c.leaseUntil) > 0;
  const heldByOther = c.claimedBy !== undefined && c.claimedBy !== me.subject && c.leaseUntil !== undefined && secondsUntil(c.leaseUntil) > 0;
  const lapsed = c.claimedBy !== undefined && c.leaseUntil !== undefined && secondsUntil(c.leaseUntil) <= 0;
  const lease = leaseText(c, me);

  const run = (verb: 'claim' | 'release' | 'checkHub' | 'prepare', extra?: { prepare: PrepareRepair }) => {
    act.mutate({ verb, caseId: c.caseId, key: intent.key(), ...(extra ?? {}) }, { onSuccess: () => intent.done() });
  };

  const timeline = [
    ...(detail.data?.audit ?? []).map((a) => ({
      at: a.at,
      title: word('repair.audit', a.action),
      // An actor without a name of its own is shown by role words, never by the account id.
      sub: [personName(a.actor, a.actorName, me), auditDetail(a.action, a.detail)].filter(Boolean).join(' · '),
    })),
    ...checks.map((h) => ({
      at: h.checkedAt,
      title: t('repair.hubCheck'),
      sub: hubSentence(h),
    })),
  ].sort((a, b) => a.at.localeCompare(b.at));

  const pendingText = c.status === 'AWAITING_APPROVAL';

  const side = (
    <>
      <div>
        <h2 className="sh">{t(pendingText ? 'repair.sideWaiting' : 'repair.sideTitle')}</h2>
        <p className="hint">{t(pendingText ? 'repair.sideWaitingSub' : 'repair.sideSub')}</p>
      </div>
      {c.status === 'DONE' ? (
        <div className="note" data-testid="case-done">
          <Icon name="check" size="sm" />
          <span>{t('repair.done', { outcome: word('repair.outcome', c.outcome), name: personName(c.decidedBy, c.decidedByName, me) })}</span>
        </div>
      ) : pendingText ? (
        <>
          <div className="note" data-testid="case-waiting">
            <Icon name="clock" size="sm" />
            <span>{t('repair.preparedText', { action: word('repair.action', c.preparedAction), name: personName(c.preparedBy, c.preparedByName, me) })}</span>
          </div>
          <FourEyes
            preparedBy={{ name: personName(c.preparedBy, c.preparedByName, me), when: c.preparedAt ? formatWhen(c.preparedAt) : '' }}
            second={{ state: 'wait', title: t('fe.checkerApproves'), sub: t('fe.waiting') }}
          />
          <Link to="/approvals" className="btn secondary block">
            {t('repair.toApprovals')}
          </Link>
        </>
      ) : isMaker && !mineLease ? (
        <>
          {heldByOther ? (
            <div className="note stop" data-testid="held">
              <Icon name="lock" size="sm" />
              <span>{lease}</span>
            </div>
          ) : (
            <button type="button" className="btn primary block" disabled={act.isPending} onClick={() => run('claim')} data-testid="claim">
              {t('repair.claim')}
            </button>
          )}
          <p className="hint">{t('repair.claimHint')}</p>
        </>
      ) : mineLease ? (
        <>
          <div className="opts" role="radiogroup" aria-label={t('repair.sideTitle')}>
            {ACTIONS.map((a) => (
              <button key={a} type="button" role="radio" aria-checked={choice === a} className={`opt${choice === a ? ' on' : ''}`} onClick={() => setChoice(a)} data-testid={`action-${a}`}>
                <span className="r" />
                <span>
                  <b>{word('repair.action', a)}</b>
                  <small>{word('repair.actionSub', a)}</small>
                </span>
              </button>
            ))}
          </div>
          <div>
            <div className="flabel" style={{ marginBottom: 6 }}>
              {t('repair.hubEvidence')}
            </div>
            {latest ? (
              <div className="note" data-testid="hub-latest">
                <Icon name="check" size="sm" />
                <span>{hubSentence(latest, latest.checkedAt)}</span>
              </div>
            ) : (
              <p className="hint">{t('repair.hubNone')}</p>
            )}
            <button type="button" className="btn secondary block" style={{ marginTop: 8 }} disabled={act.isPending} onClick={() => run('checkHub')} data-testid="check-hub">
              {t('repair.checkHub')}
            </button>
          </div>
          {choice && needsReason(choice) ? (
            <div className="field">
              <label htmlFor="repair-reason">{t('repair.failedReason')}</label>
              <select id="repair-reason" className="select input" value={reasonCode} onChange={(e) => setReasonCode(e.target.value)} data-testid="reason-code">
                <option value="">{t('repair.failedReasonChoose')}</option>
                {reasons.map((r) => (
                  <option key={r} value={r}>
                    {word('repair.failedReason', r)}
                  </option>
                ))}
              </select>
            </div>
          ) : null}
          <div className="field">
            <label htmlFor="repair-note">{t('repair.note')}</label>
            <textarea id="repair-note" className="input" value={note} maxLength={500} onChange={(e) => setNote(e.target.value)} />
          </div>
          <p className="hint" style={{ display: 'flex', gap: 8 }}>
            <Icon name="lock" size="sm" />
            {t('repair.noResubmit')}
          </p>
          <button
            type="button"
            className="btn primary block"
            disabled={!canSend(choice, reasonCode) || act.isPending}
            onClick={() => choice && run('prepare', { prepare: prepareBody(choice, reasonCode, note, latest?.checkId) })}
            data-testid="send-approval"
          >
            {t('action.sendForApproval')}
          </button>
          <ProblemNote error={act.error} testId="repair-problem" />
          <button type="button" className="btn ghost" disabled={act.isPending} onClick={() => run('release')} data-testid="give-up">
            {t('repair.giveUp')}
          </button>
          <FourEyes second={{ state: 'wait', title: t('fe.secondApproves'), sub: t('fe.afterSend') }} />
        </>
      ) : (
        <>
          {heldByOther ? (
            <div className="note stop" data-testid="held">
              <Icon name="lock" size="sm" />
              <span>{lease}</span>
            </div>
          ) : (
            <p className="hint">{t(isChecker ? 'repair.checkerReads' : 'repair.readOnly')}</p>
          )}
          {isChecker && lapsed ? (
            <button type="button" className="btn secondary block" disabled={act.isPending} onClick={() => run('release')} data-testid="release-lapsed">
              {t('repair.releaseLapsed')}
            </button>
          ) : null}
        </>
      )}
      {mineLease ? null : <ProblemNote error={act.error} testId="repair-problem" />}
    </>
  );

  const st = caseStatus(c);
  return (
    <Panes area="repair" detail={c.paymentId} list={list} side={side}>
      <div className="mh">
        <h1>{t('repair.caseTitle')}</h1>
        <p>{t('repair.caseSub')}</p>
      </div>
      <div className="card pad">
        <div style={{ display: 'flex', justifyContent: 'space-between', gap: 16 }}>
          <div>
            <div className="caps">{word('repair.kind', c.kind)}</div>
            <div className="num" style={{ fontSize: 'var(--fs-num)', fontWeight: 600, letterSpacing: '-.02em', lineHeight: 1.2 }} data-testid="case-amount">
              {formatMoney(c.amount)}
            </div>
          </div>
          <div style={{ textAlign: 'right' }}>
            <Status tone={st.tone}>{st.text}</Status>
            {c.ageing ? <div className="hint">{t('repair.inQueue', { time: formatDuration(c.ageing.ageSeconds) })}</div> : null}
          </div>
        </div>
        <div style={{ marginTop: 16 }}>
          <Kv k={t('repair.reference')}>{c.paymentId}</Kv>
          <Kv k={t('repair.why')}>{c.reasonText ?? word('repair.reason', c.reasonCode)}</Kv>
          {lease ? <Kv k={t('repair.held')}>{lease}</Kv> : null}
          {c.rejectCount > 0 ? (
            <Kv k={t('repair.sentBack')}>
              {c.lastRejectReason ?? '—'}
              {c.flaggedForSupervisor ? <small>{t('repair.flagged')}</small> : null}
            </Kv>
          ) : null}
        </div>
      </div>
      <div className="card">
        <div className="ch">
          <div>
            <h2>{t('repair.know')}</h2>
            <p>{t('repair.knowSub')}</p>
          </div>
          <Link to={`/trace/${encodeURIComponent(c.paymentId)}`} className="btn ghost" data-testid="open-trace">
            {t('repair.openTrace')} <Icon name="chev" size="sm" />
          </Link>
        </div>
        {detail.isLoading ? <Skeleton rows={2} /> : null}
        {detail.error ? <LoadError error={detail.error} /> : null}
        <div className="tl">
          {timeline.map((e, i) => (
            <div key={`${e.at}-${i}`} className="ev">
              <span className="tm">{formatWhen(e.at)}</span>
              <span>
                <b>{e.title}</b>
                {e.sub ? <small>{e.sub}</small> : null}
              </span>
            </div>
          ))}
        </div>
      </div>
    </Panes>
  );
}
