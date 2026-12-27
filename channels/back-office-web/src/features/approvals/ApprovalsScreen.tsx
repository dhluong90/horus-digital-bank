import { useRef, useState } from 'react';
import { useSession } from '../../auth/AuthContext';
import { opensArea } from '../../auth/token';
import { Link } from '../../components/Link';
import { Panes } from '../../components/Shell';
import { Blocked, Diff, Empty, FocusTitle, FourEyes, LoadError, ProblemNote, Skeleton, Status } from '../../components/parts';
import { Icon } from '../../components/Icon';
import { t, type MessageKey } from '../../i18n';
import { personName, word } from '../../labels';
import { navigate } from '../../router';
import { formatWhen } from '../../time';
import { type ControlKind, useDecideControl, useIntentKey, useKillSwitches, useLimitCaps, usePaymentBlocks, useRepairAction, useRepairCase } from '../../api/queries';
import { blockDiff, isOwn, killSwitchDiff, liftHint, limitDiff, repairDiff, stopsChanged, stopsInForce, stopsPayments, type ApprovalItem, type ApprovalKind } from './model';
import { useApprovalItems } from './useApprovalItems';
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
  const found = items.find((i) => i.kind === kind && i.id === id);
  // A request answered by someone else leaves the queue while this person is still reading it: the screen keeps it to explain why.
  const held = useRef<ApprovalItem | null>(null);
  if (found?.kind === 'recall') held.current = found;
  const retained = !found && !decided && held.current && held.current.kind === kind && held.current.id === id ? held.current : undefined;
  const selected = found ?? (decided || retained ? undefined : items[0]);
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
    <Link key={i.key} to={`/approvals/${i.kind}/${encodeURIComponent(i.id)}`} className={`row${selected?.key === i.key ? ' on' : ''}`} data-testid="approval-row">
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

  if (decided && !selected) {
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
            preparedBy={{ name: decided.preparer, when: formatWhen(decided.preparedAt) }}
            {...(decided.kind === 'recall' ? { preparedTitle: decided.preparer } : decided.kind === 'block' ? { preparedTitle: t('blocks.asked', { name: decided.preparer }) } : {})}
            second={{ state: decided.verb === 'approve' ? 'done' : 'bad', title: t(decided.verb === 'approve' ? 'fe.approvedBy' : lifted ? 'fe.liftedBy' : decided.kind === 'recall' ? 'fe.turnedDownBy' : 'fe.rejectedBy', { name: me.name }), sub: formatWhen(new Date().toISOString()) }}
          />
          <p style={{ marginTop: 16 }}>
            <button type="button" className="btn secondary" onClick={() => { setDecided(null); navigate('/approvals'); }}>
              {t('approvals.back')}
            </button>
          </p>
        </div>
      </Panes>
    );
  }

  const recallShown = selected?.kind === 'recall' ? selected : retained;
  if (recallShown) {
    return (
      <RecallDetail
        key={recallShown.key}
        item={recallShown}
        own={mine(recallShown)}
        list={list}
        onDecided={(verb, sentence) =>
          setDecided({ key: recallShown.key, kind: 'recall', verb, title: recallShown.title, result: undefined, preparer: t('recall.asked'), preparedAt: recallShown.preparedAt, sentence })
        }
      />
    );
  }

  if (!selected) {
    return (
      <Panes area="approvals" list={list} side={<div />}>
        {loading ? <Skeleton /> : error ? null : <Empty title={t('approvals.emptyTitle')} text={t('approvals.emptyText')} />}
      </Panes>
    );
  }

  return (
    <Detail
      key={selected.key}
      item={selected}
      own={mine(selected)}
      list={list}
      onDecided={(verb) => {
        const change = verb === 'approve' ? selected.killSwitch : undefined;
        const result = change ? t(change.killSwitch ? 'approvals.nowStopped' : 'approvals.nowRunning', { type: word('paymentType', change.paymentType) }) : undefined;
        setDecided({ key: selected.key, kind: selected.kind, verb, title: selected.title, result, preparer: personName(selected.preparedBy, selected.preparedByName, me, selected.preparerFallback), preparedAt: selected.preparedAt });
      }}
    />
  );
}

function Detail({ item, own, list, onDecided }: { item: ApprovalItem; own: boolean; list: React.ReactNode; onDecided: (verb: 'approve' | 'reject') => void }) {
  const me = useSession();
  const canDecide = me.scopes.has(item.decideScope);
  const caps = useLimitCaps(item.kind === 'limit');
  const switches = useKillSwitches(item.kind === 'killSwitch');
  const repair = useRepairCase(item.kind === 'repair' ? item.id : undefined);
  const blocks = usePaymentBlocks(item.kind === 'block');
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

  const decide = (verb: 'approve' | 'reject') => {
    const done = () => {
      intent.done();
      onDecided(verb);
    };
    if (item.kind === 'repair') {
      repairAction.mutate(
        { verb, caseId: item.id, key: intent.key(), ...(verb === 'reject' ? { reason: reason.trim() } : {}) },
        { onSuccess: done },
      );
    } else {
      control.mutate({ kind: item.kind as ControlKind, id: item.id, version: item.version ?? 0, key: intent.key(), decision: verb, ...(verb === 'reject' ? { reason: reason.trim() } : {}) }, { onSuccess: done });
    }
  };

  const side = (
    <>
      <div>
        <h2 className="sh">{t(own ? (item.kind === 'block' && item.preparedBy !== me.subject ? 'approvals.ownAccount' : 'approvals.yourRequest') : 'approvals.yourDecision')}</h2>
        {own ? null : <p className="hint">{t(canDecide ? 'approvals.yourDecisionSub' : 'approvals.readOnlySub')}</p>}
      </div>
      <FourEyes
        preparedBy={{ name: preparer, when: formatWhen(item.preparedAt) }}
        {...(item.kind === 'block' ? { preparedTitle: t('blocks.asked', { name: preparer }) } : {})}
        second={
          own
            ? { state: 'wait', title: t('fe.checkerApproves'), sub: t('fe.waitingChecker') }
            : { state: 'wait', title: t(canDecide ? 'fe.youDecide' : 'fe.checkerApproves'), sub: canDecide ? t('fe.now') : t('fe.waiting') }
        }
      />
      {item.kind === 'repair' && hub ? (
        <div className="note" data-testid="hub-evidence">
          <Icon name="check" size="sm" />
          <span>{hubSentence(hub, hub.checkedAt)}</span>
        </div>
      ) : null}
      {own ? (
        <p className="hint" data-testid="own-note">
          {t(item.partyId && me.linkedCustomers.includes(item.partyId) ? 'blocks.ownAccount' : 'approvals.ownRequest')}
        </p>
      ) : null}
      {outdated && !error ? (
        <p className="hint" role="status" data-testid="stops-changed">
          {t('approvals.stopsChanged')}
        </p>
      ) : null}
      {canDecide && !own && !rejecting ? (
        <div style={{ display: 'grid', gap: 12 }}>
          <button type="button" className="btn primary block" disabled={pending || waiting || outdated} onClick={() => decide('approve')} data-testid="approve">
            <Icon name="check" size="sm" />
            {t('action.approve')}
          </button>
          <button type="button" className="btn reject block" disabled={pending} onClick={() => setRejecting(true)} data-testid="reject">
            <Icon name="x" size="sm" />
            {t(item.kind === 'block' ? 'action.lift' : 'action.reject')}
          </button>
        </div>
      ) : null}
      {canDecide && !own && rejecting ? (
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
          <button type="submit" className="btn reject block" disabled={pending || reason.trim().length === 0} data-testid="reject-send">
            {t(item.block ? 'action.lift' : 'action.sendBack')}
          </button>
          <button type="button" className="btn ghost" onClick={() => setRejecting(false)}>
            {t('action.cancel')}
          </button>
        </form>
      ) : null}
      <ProblemNote error={error} testId="decision-problem" />
    </>
  );

  return (
    <Panes area="approvals" detail={item.typeLabel} list={list} side={side}>
      <div className="mh">
        <h1>{item.title}</h1>
        <p>{t(item.kind === 'block' ? 'approvals.askedByLine' : 'approvals.preparedBy', { type: item.typeLabel, name: preparer, when: formatWhen(item.preparedAt) })}</p>
      </div>
      <div className="card pad">
        <div className="caps" style={{ marginBottom: 12 }}>
          {t('approvals.whatChanges')}
        </div>
        {unread ? <LoadError error={unread} /> : waiting ? <Skeleton rows={3} /> : <Diff rows={rows} />}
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
          {stops.map((s) => (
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
      {canDecide ? (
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
      ) : own ? null : (
        <Status tone="idle">{t('approvals.readOnly')}</Status>
      )}
    </Panes>
  );
}
