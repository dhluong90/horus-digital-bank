import { useState } from 'react';
import { useSession } from '../../auth/AuthContext';
import { opensArea } from '../../auth/token';
import { ApiError } from '../../api/client';
import { Link } from '../../components/Link';
import { Panes } from '../../components/Shell';
import { Blocked, Diff, Empty, FocusTitle, FourEyes, Kv, LoadError, ProblemNote, Skeleton } from '../../components/parts';
import { Icon } from '../../components/Icon';
import { t, type MessageKey } from '../../i18n';
import { personName, word } from '../../labels';
import { navigate } from '../../router';
import { formatWhen, formatWhenInline } from '../../time';
import { type ControlKind, useControlNow, useDecideControl, useIntentKey, useKillSwitches, useLimitCaps, usePaymentBlocks, useRepairAction, useRepairCase } from '../../api/queries';
import { blockDiff, blockOutcome, changeOutcome, isOwn, killSwitchDiff, liftHint, limitDiff, repairDiff, repairOutcome, stopsChanged, stopsInForce, stopsPayments, type ApprovalItem, type ApprovalKind, type Outcome } from './model';
import { useApprovalItems, useNamedRequest } from './useApprovalItems';
import { customerCell } from '../blocks/model';
import { RecallDetail } from './RecallDetail';
import { hubSentence } from '../repair/words';
import { formatMoney } from '../../money';

const AFTER_APPROVE: Record<ApprovalKind, readonly MessageKey[]> = {
  repair: ['after.repair.1', 'after.repair.2', 'after.repair.3'],
  limit: ['after.limit.1', 'after.limit.2', 'after.limit.3'],
  killSwitch: ['after.switch.1', 'after.switch.2'],
  block: ['after.block.1', 'after.block.2'],
  recall: [],
};

const ENDED: Record<Outcome['verb'], { state: 'done' | 'bad'; title: MessageKey }> = {
  approved: { state: 'done', title: 'fe.approvedBy' },
  rejected: { state: 'bad', title: 'fe.rejectedBy' },
  lifted: { state: 'bad', title: 'fe.liftedBy' },
  lapsed: { state: 'bad', title: 'fe.lapsed' },
  endedByHub: { state: 'done', title: 'fe.endedByHub' },
};

interface Decided {
  key: string;
  kind: ApprovalKind;
  verb: 'approve' | 'reject';
  title: string;
  /** What is in force now, for a switch that was approved. */
  result: string | undefined;
  preparer: string;
  preparedAt: string;
  /** What the API says became of the request, when it says more than approved or turned down. */
  sentence?: string | undefined;
}

export function ApprovalsScreen({ kind, id }: { kind: string | undefined; id: string | undefined }) {
  const me = useSession();
  const { items, loading, error } = useApprovalItems();
  const [decided, setDecided] = useState<Decided | null>(null);
  // The request on the screen stays there until the person chooses another, also when it leaves the list because someone else decided it.
  const [open, setOpen] = useState<ApprovalItem | null>(null);
  const named = kind !== undefined && id !== undefined;
  const wanted = named ? `${kind}:${id}` : open?.key;
  const listed = items.find((i) => i.key === wanted);
  const showDecided = decided !== null && decided.key === wanted;
  const held = !showDecided && open?.key === wanted ? open : undefined;
  // A repair that was sent back and prepared again has the same key and a new time: that is a new request, and it opens on a click only.
  const before = showDecided ? decided.preparedAt : held?.preparedAt;
  const newer = listed && before !== undefined && listed.preparedAt !== before ? listed : undefined;
  const shown = newer ? held : (listed ?? held);
  const show = (i: ApprovalItem) => {
    setDecided(null);
    setOpen(i);
  };
  const byId = useNamedRequest(kind, id, named && !loading && !shown && !showDecided && opensArea(me, 'approvals'));
  // The first request opens by itself only when the address names none, and once every list is here so that it cannot change.
  const selected = showDecided ? undefined : (shown ?? (named ? byId.item : loading ? undefined : items[0]));
  if (selected && (selected.key !== open?.key || selected.version !== open.version)) setOpen(selected);
  const mine = (i: ApprovalItem) => isOwn(i, me);
  const canDecide = (i: ApprovalItem) => me.scopes.has(i.decideScope);
  const forYou = items.filter((i) => !mine(i) && canDecide(i));
  const waitingChecker = items.filter((i) => !mine(i) && !canDecide(i));
  // A block on the caller's own account that someone else asked for is not the caller's request: it has its own heading.
  const ownAccount = (i: ApprovalItem) => i.kind === 'block' && mine(i) && i.preparedBy !== me.subject;
  const yours = items.filter((i) => mine(i) && !ownAccount(i));
  const accountOwn = items.filter(ownAccount);

  if (!opensArea(me, 'approvals')) {
    return (
      <Panes area="approvals">
        <div className="card">
          <Blocked />
        </div>
      </Panes>
    );
  }

  const row = (i: ApprovalItem) => (
    <Link key={i.key} to={`/approvals/${i.kind}/${encodeURIComponent(i.id)}`} className={`row${selected?.key === i.key && !newer ? ' on' : ''}`} data-testid="approval-row" onFollow={() => show(i)}>
      <b>{i.title}</b>
      <span />
      <span className="sub">
        <small>
          {i.kind === 'recall' ? i.typeLabel : `${i.typeLabel} · ${personName(i.preparedBy, i.preparedByName, me, i.preparerFallback)}`}
        </small>
        <small>{formatWhen(i.preparedAt)}</small>
      </span>
    </Link>
  );

  const list = (
    <>
      <div className="phead">
        <h2>{t('approvals.title')}</h2>
        {loading || error ? null : <p>{t('approvals.count', { n: items.length })}</p>}
      </div>
      {loading ? <Skeleton rows={3} /> : null}
      {error ? <LoadError error={error} /> : null}
      {forYou.length > 0 ? (
        <>
          <div className="group-h caps">{t('approvals.forYou')}</div>
          {forYou.map(row)}
        </>
      ) : null}
      {waitingChecker.length > 0 ? (
        <>
          <div className="group-h caps">{t('approvals.waitingChecker')}</div>
          {waitingChecker.map(row)}
        </>
      ) : null}
      {accountOwn.length > 0 ? (
        <>
          <div className="group-h caps">{t('approvals.ownAccount')}</div>
          {accountOwn.map(row)}
        </>
      ) : null}
      {yours.length > 0 ? (
        <>
          <div className="group-h caps">{t('approvals.yours')}</div>
          {yours.map(row)}
        </>
      ) : null}
    </>
  );

  if (decided && showDecided) {
    const lifted = decided.kind === 'block';
    return (
      <Panes area="approvals" detail={t('approvals.decidedCrumb')} list={list} side={<div />}>
        <div className="mh">
          <FocusTitle>{decided.title}</FocusTitle>
          <p data-testid="decided">{decided.sentence ?? t(decided.verb === 'approve' ? 'approvals.approved' : lifted ? 'approvals.lifted' : 'approvals.rejected')}</p>
          {decided.result ? <p data-testid="decided-result">{decided.result}</p> : null}
        </div>
        <div className="card pad">
          <FourEyes
            ended
            preparedBy={{ name: decided.preparer, when: formatWhen(decided.preparedAt) }}
            {...(decided.kind === 'recall' ? { preparedTitle: decided.preparer } : decided.kind === 'block' ? { preparedTitle: t('blocks.asked', { name: decided.preparer }) } : {})}
            second={{ state: decided.verb === 'approve' ? 'done' : 'bad', title: t(decided.verb === 'approve' ? 'fe.approvedBy' : lifted ? 'fe.liftedBy' : decided.kind === 'recall' ? 'fe.turnedDownBy' : 'fe.rejectedBy', { name: me.name }), sub: formatWhen(new Date().toISOString()) }}
          />
          {newer ? <Newer onOpen={() => show(newer)} /> : null}
          <p style={{ marginTop: 16 }}>
            <button type="button" className="btn secondary" onClick={() => { setDecided(null); setOpen(null); navigate('/approvals'); }}>
              {t('approvals.back')}
            </button>
          </p>
        </div>
      </Panes>
    );
  }

  if (!selected && named && !loading && !byId.loading) {
    const back = byId.sentBack;
    return (
      <Panes area="approvals" list={list} side={<div />}>
        {back ? (
          <>
            <div className="mh">
              <h1>{t('approvals.repairOf', { ref: back.paymentId })}</h1>
              <p>{t('approvals.sentBackToQueue')}</p>
            </div>
            <div className="card pad">
              <Kv k={t('approvals.sentBackBy')}>
                {back.by ? personName(back.by, back.byName, me) : t('who.colleague')}
                {back.at ? <small>{formatWhen(back.at)}</small> : null}
              </Kv>
              <Kv k={t('approvals.decisionReason')}>{back.reason ?? '—'}</Kv>
              <p style={{ marginTop: 16 }}>
                <Link to="/repair" className="btn secondary">
                  {t('approvals.openQueue')}
                </Link>
              </p>
            </div>
          </>
        ) : byId.error ? (
          <div data-testid="named-unread">
            <LoadError error={byId.error} />
          </div>
        ) : (
          <div className="mh">
            <h1>{t('approvals.notFound')}</h1>
            <p>{t('approvals.notFoundText')}</p>
          </div>
        )}
      </Panes>
    );
  }

  if (selected?.kind === 'recall') {
    return (
      <RecallDetail
        key={selected.key}
        item={selected}
        own={mine(selected)}
        unlisted={!loading && !listed}
        list={list}
        onDecided={(verb, sentence) =>
          setDecided({ key: selected.key, kind: 'recall', verb, title: selected.title, result: undefined, preparer: t('recall.asked'), preparedAt: selected.preparedAt, sentence })
        }
      />
    );
  }

  if (!selected) {
    return (
      <Panes area="approvals" list={list} side={<div />}>
        {loading || named ? <Skeleton /> : error ? null : <Empty title={t('approvals.emptyTitle')} text={t('approvals.emptyText')} />}
      </Panes>
    );
  }

  return (
    <Detail
      key={`${selected.key}@${selected.preparedAt}`}
      item={selected}
      own={mine(selected)}
      canDecide={canDecide(selected)}
      unlisted={!loading && !listed}
      onOpenNewer={newer ? () => show(newer) : undefined}
      list={list}
      onDecided={(verb) => {
        const change = verb === 'approve' ? selected.killSwitch : undefined;
        const result = change ? t(change.killSwitch ? 'approvals.nowStopped' : 'approvals.nowRunning', { type: word('paymentType', change.paymentType) }) : undefined;
        setDecided({ key: selected.key, kind: selected.kind, verb, title: selected.title, result, preparer: personName(selected.preparedBy, selected.preparedByName, me, selected.preparerFallback), preparedAt: selected.preparedAt });
      }}
    />
  );
}

interface DetailProps {
  item: ApprovalItem;
  own: boolean;
  /** The person may decide this kind. The API asks for the role on every decision. */
  canDecide: boolean;
  /** The request is not in the lists of what waits. */
  unlisted: boolean;
  /** Opens the request that was prepared after this one ended, when there is one. */
  onOpenNewer: (() => void) | undefined;
  list: React.ReactNode;
  onDecided: (verb: 'approve' | 'reject') => void;
}

/** The same repair was prepared again. It is another request, so the person chooses to open it. */
function Newer({ onOpen }: { onOpen: () => void }) {
  return (
    <div data-testid="newer" role="status" style={{ display: 'grid', gap: 12, marginTop: 16 }}>
      <p>{t('approvals.newer')}</p>
      <button type="button" className="btn secondary" onClick={onOpen}>
        {t('approvals.openNewer')}
      </button>
    </div>
  );
}

function Detail({ item, own, canDecide, unlisted, onOpenNewer, list, onDecided }: DetailProps) {
  const me = useSession();
  const caps = useLimitCaps(item.kind === 'limit');
  const switches = useKillSwitches(item.kind === 'killSwitch');
  const repair = useRepairCase(item.kind === 'repair' ? item.id : undefined);
  const blocks = usePaymentBlocks(item.kind === 'block');
  const isControl = item.kind !== 'repair' && item.kind !== 'recall';
  const now = useControlNow(isControl ? (item.kind as ControlKind) : 'limit', item.id, unlisted && isControl);
  const control = useDecideControl();
  const repairAction = useRepairAction();
  const intent = useIntentKey();
  const [rejecting, setRejecting] = useState(false);
  const [reason, setReason] = useState('');

  const hub = repair.data?.hubChecks.find((h) => h.checkId === item.repair?.preparedCheckId) ?? repair.data?.hubChecks[0];
  const rows =
    item.kind === 'repair' && item.repair
      ? repairDiff(item.repair, hub)
      : item.kind === 'limit' && item.limit
        ? limitDiff(item.limit, caps.data?.data ?? [])
        : item.kind === 'killSwitch' && item.killSwitch
          ? killSwitchDiff(item.killSwitch, switches.data?.data ?? [])
          : item.block
            ? blockDiff(item.block)
            : [];
  const waiting = (item.kind === 'limit' && caps.isLoading) || (item.kind === 'killSwitch' && switches.data === undefined) || (item.kind === 'repair' && repair.isLoading);
  const unread = item.kind === 'killSwitch' && switches.data === undefined ? switches.error : null;
  const stops = item.killSwitch ? stopsInForce(item.killSwitch, switches.data?.data ?? []) : [];
  const outdated = item.killSwitch !== undefined && switches.data !== undefined && stopsChanged(item.killSwitch, switches.data.data);
  const repairReason = item.repair?.preparedReasonCode ? word('repair.failedReason', item.repair.preparedReasonCode) : undefined;
  const repairText = item.repair ? [repairReason, item.repair.preparedNote].filter(Boolean).join('. ') || undefined : undefined;
  const reasonText = repairText ?? item.limit?.reason ?? item.killSwitch?.reason ?? item.block?.reason ?? '';
  const preparer = personName(item.preparedBy, item.preparedByName, me, item.preparerFallback);
  const pending = control.isPending || repairAction.isPending;
  const error = control.error ?? repairAction.error;

  const conflict = error instanceof ApiError && (error.status === 409 || error.status === 412);
  const change = now.limit ?? now.killSwitch;
  // Read by id, a request can still wait although the lists do not have it yet: then it is open for a decision.
  const caseNow = repair.data?.repairCase;
  const waits =
    item.kind === 'repair' ? caseNow?.status === 'AWAITING_APPROVAL' && caseNow.preparedAt === item.preparedAt : (now.block ?? change)?.status === 'PENDING_APPROVAL';
  const settled = onOpenNewer !== undefined || (unlisted && (conflict || !waits));
  const outcome = !settled
    ? undefined
    : item.kind === 'repair'
      ? repair.data && item.repair && repairOutcome(repair.data, item.repair)
      : now.block
        ? blockOutcome(now.block)
        : change && changeOutcome(change);
  const mayDecide = canDecide && !own;
  // A block from a list that is being read again, or could not be, may be decided already: nobody decides it until the list is fresh.
  const rereading = item.kind === 'block' && !unlisted && (blocks.isFetching || blocks.isError);
  const second: React.ComponentProps<typeof FourEyes>['second'] = outcome
    ? { state: ENDED[outcome.verb].state, title: t(ENDED[outcome.verb].title, { name: outcome.by ? personName(outcome.by, outcome.byName, me) : t('who.colleague') }), sub: outcome.at ? formatWhen(outcome.at) : '' }
    : settled
      ? { state: 'wait', title: t('fe.noLongerWaiting'), sub: '' }
      : own
        ? { state: 'wait', title: t('fe.checkerApproves'), sub: t('fe.waitingChecker') }
        : { state: 'wait', title: t(canDecide ? 'fe.youDecide' : 'fe.checkerApproves'), sub: canDecide ? t('fe.now') : t('fe.waiting') };
  // The customer's own block asked for by someone else is not this person's request, and says why they cannot decide it.
  const ownAccount = item.partyId !== undefined && me.linkedCustomers.includes(item.partyId);
  const heading: [MessageKey, MessageKey] = settled
    ? ['approvals.settled', onOpenNewer ? 'approvals.closedSub' : 'approvals.settledSub']
    : own
      ? [ownAccount && item.preparedBy !== me.subject ? 'approvals.ownAccount' : 'approvals.yourRequest', ownAccount ? 'blocks.ownAccount' : 'approvals.ownRequest']
      : canDecide
        ? ['approvals.yourDecision', 'approvals.yourDecisionSub']
        : ['approvals.needsChecker', 'approvals.needsCheckerSub'];

  const decide = (verb: 'approve' | 'reject') => {
    const done = () => {
      intent.done();
      onDecided(verb);
    };
    if (item.kind === 'repair') {
      repairAction.mutate(
        { verb, caseId: item.id, version: item.version, key: intent.key(), ...(verb === 'reject' ? { reason: reason.trim() } : {}) },
        { onSuccess: done },
      );
    } else {
      control.mutate({ kind: item.kind as ControlKind, id: item.id, version: item.version ?? 0, key: intent.key(), decision: verb, ...(verb === 'reject' ? { reason: reason.trim() } : {}) }, { onSuccess: done });
    }
  };

  const side = (
    <>
      <div>
        <h2 className="sh" data-testid="decision-heading">{t(heading[0])}</h2>
        <p className="hint" data-testid={own && !settled ? 'own-note' : 'decision-note'}>{t(heading[1])}</p>
      </div>
      {settled && conflict ? (
        <div className="note stop" role="alert" data-testid="decided-first">
          <Icon name="warn" />
          <div>
            <b>{t('approvals.firstTitle')}</b>
            <div>{t('approvals.firstText')}</div>
          </div>
        </div>
      ) : null}
      <FourEyes
        preparedBy={{ name: preparer, when: formatWhen(item.preparedAt) }}
        {...(item.kind === 'block' ? { preparedTitle: t('blocks.asked', { name: preparer }) } : {})}
        second={second}
        ended={settled}
      />
      {outcome?.reason ? <Kv k={t('approvals.decisionReason')}>{outcome.reason}</Kv> : null}
      {item.kind === 'repair' && hub && !settled ? (
        <div className="note" data-testid="hub-evidence">
          <Icon name="check" size="sm" />
          <span>{hubSentence(hub, hub.checkedAt)}</span>
        </div>
      ) : null}
      {outdated && !settled && !error ? (
        <p className="hint" role="status" data-testid="stops-changed">
          {t('approvals.stopsChanged')}
        </p>
      ) : null}
      {mayDecide && !settled && item.kind === 'block' && !unlisted && blocks.isError ? (
        <div role="alert" data-testid="blocks-unread" style={{ display: 'grid', gap: 12 }}>
          <p className="hint">{t('approvals.blocksUnread')}</p>
          <button type="button" className="btn secondary block" disabled={blocks.isFetching} onClick={() => void blocks.refetch()} data-testid="try-again">
            {t('action.tryAgain')}
          </button>
        </div>
      ) : null}
      {mayDecide && !settled && !rejecting ? (
        <div style={{ display: 'grid', gap: 12 }}>
          <button type="button" className="btn primary block" disabled={pending || waiting || outdated || rereading} onClick={() => decide('approve')} data-testid="approve">
            <Icon name="check" size="sm" />
            {t('action.approve')}
          </button>
          <button type="button" className="btn reject block" disabled={pending || rereading} onClick={() => setRejecting(true)} data-testid="reject">
            <Icon name="x" size="sm" />
            {t(item.kind === 'block' ? 'action.lift' : 'action.reject')}
          </button>
        </div>
      ) : null}
      {settled && rejecting && reason.trim() !== '' && outcome?.by !== me.subject ? (
        <div data-testid="unsent-reason" style={{ whiteSpace: 'pre-wrap' }}>
          <Kv k={t('approvals.unsentReason')}>{reason.trim()}</Kv>
        </div>
      ) : null}
      {onOpenNewer ? <Newer onOpen={onOpenNewer} /> : null}
      {mayDecide && !settled && rejecting ? (
        <form
          style={{ display: 'grid', gap: 12 }}
          onSubmit={(e) => {
            e.preventDefault();
            decide('reject');
          }}
        >
          <div className="field">
            <label htmlFor="reject-reason">{t(item.block ? 'approvals.liftReason' : 'approvals.rejectReason')}</label>
            <textarea id="reject-reason" className="input" value={reason} maxLength={200} onChange={(e) => setReason(e.target.value)} />
            <span className="hint">{item.block ? liftHint(item.block, blocks.data?.data ?? [], new Date()) : t('approvals.rejectHint')}</span>
          </div>
          <button type="submit" className="btn reject block" disabled={pending || rereading || reason.trim().length === 0} data-testid="reject-send">
            {t(item.block ? 'action.lift' : 'action.sendBack')}
          </button>
          <button type="button" className="btn ghost" onClick={() => setRejecting(false)}>
            {t('action.cancel')}
          </button>
        </form>
      ) : null}
      <ProblemNote error={settled && conflict ? null : error} testId="decision-problem" />
    </>
  );

  return (
    <Panes area="approvals" detail={item.typeLabel} list={list} side={side}>
      <div className="mh">
        <h1>{item.title}</h1>
        <p>{t(item.kind === 'block' ? 'approvals.askedByLine' : 'approvals.preparedBy', { type: item.typeLabel, name: preparer, when: formatWhenInline(item.preparedAt) })}</p>
      </div>
      <div className="card pad">
        <div className="caps" style={{ marginBottom: 12 }}>
          {t(settled ? 'approvals.wasAsked' : 'approvals.whatChanges')}
        </div>
        {settled ? rows.map((r) => <Kv key={r.label} k={r.label}>{r.after}</Kv>) : unread ? <LoadError error={unread} /> : waiting ? <Skeleton rows={3} /> : <Diff rows={rows} />}
        <div style={{ marginTop: 16 }}>
          {item.block ? (
            <div className="kv" data-testid="block-customer">
              <span className="k">{t('blocks.customerLabel')}</span>
              <span className="v">
                {customerCell(item.block).main}
                {customerCell(item.block).small ? <small>{customerCell(item.block).small}</small> : null}
              </span>
            </div>
          ) : null}
          <div className="kv">
            <span className="k">{t('approvals.reason')}</span>
            <span className="v">{reasonText || '—'}</span>
          </div>
          <div className="kv">
            <span className="k">{t(item.kind === 'block' ? 'approvals.askedByLabel' : 'approvals.preparedByLabel')}</span>
            <span className="v">
              {preparer}
              <small>{formatWhen(item.preparedAt)}</small>
            </span>
          </div>
          {(settled ? [] : stops).map((s) => (
            <div className="kv" key={s.changeId} data-testid="stop-in-force">
              <span className="k">{t(item.killSwitch?.killSwitch ? 'approvals.otherStop' : 'approvals.liftsStop')}</span>
              <span className="v">
                {s.reason}
                <small>{t('approvals.stopBy', { name: personName(s.approvedBy, undefined, me), when: formatWhen(s.approvedAt) })}</small>
              </span>
            </div>
          ))}
          {item.repair ? (
            <div className="kv">
              <span className="k">{t('repair.amount')}</span>
              <span className="v">{formatMoney(item.repair.amount)}</span>
            </div>
          ) : null}
        </div>
      </div>
      {canDecide && !settled ? (
        <div className="card pad">
          <div className="caps" style={{ marginBottom: 8 }}>
            {t('approvals.afterApprove')}
          </div>
          <ul className="check-list" style={{ listStyle: 'none', display: 'grid', gap: 8 }}>
            {AFTER_APPROVE[item.kind].map((k) => (
              <li key={k} style={{ display: 'flex', gap: 12 }}>
                <Icon name="check" size="sm" />
                {t(k)}
              </li>
            ))}
            {stopsPayments(item) ? (
              <li data-testid="stop-leaves" style={{ display: 'flex', gap: 12 }}>
                <span aria-hidden="true" style={{ flex: 'none', width: 16 }} />
                {t('after.stop.leaves')}
              </li>
            ) : null}
          </ul>
        </div>
      ) : null}
    </Panes>
  );
}
