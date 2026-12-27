import { useEffect, useRef, useState, type FormEvent } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { useSession } from '../../auth/AuthContext';
import { opensArea } from '../../auth/token';
import { ApiError } from '../../api/client';
import { SCOPE } from '../../config';
import { Icon } from '../../components/Icon';
import { Link } from '../../components/Link';
import { Panes } from '../../components/Shell';
import { Blocked, Empty, FourEyes, Kv, LoadError, ProblemNote, Skeleton, Status } from '../../components/parts';
import { t } from '../../i18n';
import { personName } from '../../labels';
import { formatWhen, formatWhenInline } from '../../time';
import { useBlockCustomer, useCustomerLookup, useDecideControl, useIntentKey, useKillSwitches, usePaymentBlock, usePaymentBlocks, type PaymentBlock } from '../../api/queries';
import { liftHint } from '../approvals/model';
import { blockTypeOptions, canBlock, whyNotLift, changedNote, customerCell, lookupOutcome, sortBlocks, stoppedWord } from './model';

/** The lift pane keeps the block it was opened on: another person may lift it, and it then leaves the list while the pane still explains why. */
type Panel = { kind: 'form' } | { kind: 'lift'; block: PaymentBlock; opener: HTMLElement | null };

/** Customers who cannot pay now: the list, and beside it the form that starts a block (a maker) or lifts one (a checker). */
export function BlocksScreen() {
  const me = useSession();
  const qc = useQueryClient();
  const blocks = usePaymentBlocks(opensArea(me, 'blocks'), ['PENDING_APPROVAL', 'APPROVED']);
  const [panel, setPanel] = useState<Panel>({ kind: 'form' });
  const [started, setStarted] = useState<PaymentBlock | null>(null);
  const [liftedLine, setLiftedLine] = useState<string | null>(null);
  const title = useRef<HTMLHeadingElement>(null);
  const canMake = me.scopes.has(SCOPE.make);
  const canCheck = me.scopes.has(SCOPE.check);

  if (!opensArea(me, 'blocks')) {
    return (
      <Panes area="blocks">
        <div className="card">
          <Blocked />
        </div>
      </Panes>
    );
  }

  const all = blocks.data?.data ?? [];
  const rows = sortBlocks(all);
  const pinned = started ? rows.findIndex((b) => b.blockId === started.blockId) : -1;
  const shown = pinned > 0 ? [rows[pinned] as PaymentBlock, ...rows.filter((_, i) => i !== pinned)] : rows;
  const liftButton = (b: PaymentBlock, who: string) => (
    <button
      type="button"
      className="btn ghost"
      aria-label={t('blocks.liftFor', { who })}
      onClick={(e) => {
        setLiftedLine(null);
        setPanel({ kind: 'lift', block: b, opener: e.currentTarget });
      }}
      data-testid="lift-open"
    >
      {t('blocks.liftShort')}
    </button>
  );
  const lifting = panel.kind === 'lift' ? panel.block : undefined;

  const closeLift = () => {
    const opener = panel.kind === 'lift' ? panel.opener : null;
    setPanel({ kind: 'form' });
    setTimeout(() => opener?.focus(), 0);
  };

  const side =
    panel.kind === 'lift' && lifting && canCheck ? (
      <LiftPane
        key={lifting.blockId}
        block={lifting}
        blocks={all}
        onCancel={closeLift}
        onLifted={() => {
          setLiftedLine(t('blocks.liftedLine', { who: customerCell(lifting).main }));
          setPanel({ kind: 'form' });
          setTimeout(() => title.current?.focus(), 0);
        }}
      />
    ) : canMake ? (
      started ? (
        <StartedPane block={started} onAnother={() => setStarted(null)} />
      ) : (
        <BlockForm onStarted={setStarted} />
      )
    ) : undefined;

  return (
    <Panes area="blocks" side={side}>
      <div className="mh">
        <h1 ref={title} tabIndex={-1}>
          {t('blocks.title')}
        </h1>
        <p>{t('blocks.sub')}</p>
        {liftedLine ? (
          <p role="status" data-testid="lifted-line" style={{ color: 'var(--deep)', fontWeight: 600 }}>
            {liftedLine}
          </p>
        ) : null}
      </div>
      <div className="card">
        {blocks.isLoading ? (
          <Skeleton rows={3} />
        ) : blocks.error ? (
          <LoadError error={blocks.error} onRetry={() => void blocks.refetch()} />
        ) : shown.length === 0 ? (
          <Empty title={t('blocks.emptyTitle')} text={t('blocks.emptyText')} />
        ) : (
          <table className="t" data-testid="blocks-table">
            <thead>
              <tr>
                <th scope="col">{t('blocks.colCustomer')}</th>
                <th scope="col">{t('blocks.colStopped')}</th>
                <th scope="col">{t('blocks.colAskedBy')}</th>
                <th scope="col">{t('blocks.colApprovedBy')}</th>
                {canCheck ? <th scope="col">{t('blocks.colAction')}</th> : null}
              </tr>
            </thead>
            <tbody>
              {shown.map((b) => {
                const who = customerCell(b);
                const waiting = b.status === 'PENDING_APPROVAL';
                return (
                  <tr key={b.blockId} className={started?.blockId === b.blockId || (panel.kind === 'lift' && panel.block.blockId === b.blockId) ? 'on' : undefined} data-testid="block-row">
                    <td>
                      <b>{who.main}</b>
                      {who.small ? <small>{who.small}</small> : null}
                    </td>
                    <td>
                      {stoppedWord(b)}
                      <small>{b.reason}</small>
                    </td>
                    <td>
                      {personName(b.createdBy, b.createdByName, me, t('who.maker'))}
                      <small>{formatWhen(b.createdAt)}</small>
                    </td>
                    <td>
                      {waiting ? (
                        <>
                          <Status tone="wait">{t('blocks.notApproved')}</Status>
                          <small>{t('blocks.lapses', { when: formatWhenInline(b.expiresAt) })}</small>
                        </>
                      ) : (
                        <>
                          {personName(b.approvedBy, b.approvedByName, me, t('blocks.aColleague'))}
                          {b.approvedAt ? <small>{formatWhen(b.approvedAt)}</small> : null}
                        </>
                      )}
                    </td>
                    {canCheck ? (
                      <td>
                        {waiting ? (
                          <>
                            <Link to={`/approvals/block/${encodeURIComponent(b.blockId)}`} className="btn ghost" aria-label={t('blocks.seeRequestFor', { who: who.main })} onFollow={() => void qc.invalidateQueries({ queryKey: ['blocks'] })}>
                              {t('blocks.seeRequest')}
                            </Link>
                            {b.createdBy === me.subject && !whyNotLift(b, me) ? liftButton(b, who.main) : null}
                          </>
                        ) : whyNotLift(b, me) ? (
                          <small data-testid="asker-note">{t(whyNotLift(b, me) === 'ownAccount' ? 'blocks.ownAccountShort' : 'blocks.askerCannotLift')}</small>
                        ) : (
                          liftButton(b, who.main)
                        )}
                      </td>
                    ) : null}
                  </tr>
                );
              })}
            </tbody>
          </table>
        )}
      </div>
    </Panes>
  );
}

function BlockForm({ onStarted }: { onStarted: (b: PaymentBlock) => void }) {
  const [number, setNumber] = useState('');
  const [type, setType] = useState('');
  const [reason, setReason] = useState('');
  const lookup = useCustomerLookup();
  const block = useBlockCustomer();
  const switches = useKillSwitches(true);
  const intent = useIntentKey();
  const numberBox = useRef<HTMLInputElement>(null);
  const found = lookupOutcome(lookup.data, lookup.error);
  const refusal = block.error instanceof ApiError ? block.error.code : undefined;
  const unknown = found.state === 'unknown' || refusal === 'CUSTOMER_NOT_FOUND';
  const already = refusal === 'BLOCK_ALREADY_IN_FORCE';
  const ready = number.trim() !== '' && canBlock(found, reason);

  useEffect(() => {
    if (found.state === 'unknown' || found.state === 'failed') numberBox.current?.focus();
  }, [found.state]);

  // A key stands for one request. Any change to the request is a new attempt; a retry of the same one keeps its key.
  const edit = <T,>(set: (v: T) => void) => (v: T) => {
    intent.done();
    block.reset();
    set(v);
  };

  const find = (e: FormEvent) => {
    e.preventDefault();
    if (number.trim() !== '') lookup.mutate(number.trim());
  };
  const send = (e: FormEvent) => {
    e.preventDefault();
    if (!ready || block.isPending) return;
    block.mutate(
      { number: number.trim(), key: intent.key(), reason: reason.trim(), ...(type ? { paymentType: type } : {}) },
      {
        onSuccess: (b) => {
          intent.done();
          onStarted(b);
        },
      },
    );
  };

  return (
    <>
      <div>
        <h2 className="sh">{t('blocks.formTitle')}</h2>
      </div>
      <form onSubmit={find} style={{ display: 'grid', gap: 8 }} aria-label={t('blocks.findForm')}>
        <div className="field">
          <label htmlFor="block-number">{t('blocks.number')}</label>
          <div style={{ display: 'flex', gap: 8 }}>
            <input
              id="block-number"
              ref={numberBox}
              className="input"
              value={number}
              autoComplete="off"
              aria-invalid={unknown}
              aria-describedby={unknown ? 'block-number-error' : undefined}
              onChange={(e) => {
                edit(setNumber)(e.target.value);
                lookup.reset();
              }}
            />
            <button type="submit" className="btn secondary" disabled={number.trim() === '' || lookup.isPending} data-testid="find">
              {t(lookup.isPending ? 'blocks.finding' : 'blocks.find')}
            </button>
          </div>
        </div>
        <div aria-live="polite" role="status">
          {found.state === 'found' ? (
            <div data-testid="found">
              <b>{found.name}</b>
              <span className="hint" style={{ display: 'block' }}>
                {t('blocks.checkName')}
              </span>
            </div>
          ) : null}
          {found.state === 'down' ? (
            <div data-testid="lookup-down">
              <Status tone="wait">{t('blocks.nameDown')}</Status>
              <span className="hint" style={{ display: 'block' }}>
                {t('blocks.nameDownText')}
              </span>
            </div>
          ) : null}
        </div>
        {unknown ? (
          <p id="block-number-error" role="alert" className="hint" data-testid="unknown-number" style={{ color: 'var(--bad)' }}>
            {t('blocks.unknownNumber')}
          </p>
        ) : null}
        {found.state === 'failed' ? <ProblemNote error={found.error} testId="lookup-problem" /> : null}
      </form>
      <form onSubmit={send} style={{ display: 'grid', gap: 14 }} aria-label={t('blocks.formTitle')}>
        <div className="field">
          <label htmlFor="block-type">{t('blocks.type')}</label>
          <select id="block-type" className="select input" value={type} onChange={(e) => edit(setType)(e.target.value)}>
            <option value="">{t('blocks.allTypes')}</option>
            {blockTypeOptions(switches.data?.paymentTypes ?? []).map((x) => (
              <option key={x.code} value={x.code}>
                {x.label}
              </option>
            ))}
          </select>
          <span className="hint">{t('after.stop.leaves')}</span>
        </div>
        <div className="field">
          <label htmlFor="block-reason">{t('blocks.reason')}</label>
          <textarea id="block-reason" className="input" maxLength={200} value={reason} aria-describedby="block-reason-hint" onChange={(e) => edit(setReason)(e.target.value)} />
          <span id="block-reason-hint" className="hint">
            {t('blocks.reasonHint')}
          </span>
        </div>
        <p className="hint" data-testid="before-now">
          {t('blocks.beforeNow')}
        </p>
        {found.state === 'idle' ? (
          <p className="hint" data-testid="press-find">
            {t('blocks.pressFind')}
          </p>
        ) : null}
        <button type="submit" className="btn primary block" disabled={!ready || block.isPending} data-testid="block-now">
          {t(block.isPending ? 'blocks.blocking' : 'blocks.blockNow')}
        </button>
        {already ? (
          <p role="alert" className="hint" data-testid="already-blocked" style={{ color: 'var(--bad)' }}>
            {t('blocks.already')}
          </p>
        ) : unknown ? null : (
          <ProblemNote error={block.error} testId="block-problem" />
        )}
      </form>
    </>
  );
}

function StartedPane({ block, onAnother }: { block: PaymentBlock; onAnother: () => void }) {
  const me = useSession();
  const who = customerCell(block).main;
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => heading.current?.focus(), []);
  return (
    <>
      <div role="status">
        <h2 className="sh" ref={heading} tabIndex={-1} data-testid="started">
          {t('blocks.startedTitle', { who })}
        </h2>
        <p className="hint">{t('blocks.startedText', { when: formatWhenInline(block.expiresAt) })}</p>
      </div>
      <FourEyes
        preparedBy={{ name: personName(block.createdBy, block.createdByName, me, t('who.maker')), when: formatWhen(block.createdAt) }}
        preparedTitle={t('blocks.asked', { name: personName(block.createdBy, block.createdByName, me, t('who.maker')) })}
        second={{ state: 'wait', title: t('fe.checkerApproves'), sub: t('fe.waitingChecker') }}
      />
      <button type="button" className="btn secondary block" onClick={onAnother} data-testid="block-another">
        {t('blocks.another')}
      </button>
    </>
  );
}

function LiftPane({ block, blocks, onCancel, onLifted }: { block: PaymentBlock; blocks: readonly PaymentBlock[]; onCancel: () => void; onLifted: () => void }) {
  const me = useSession();
  const [reason, setReason] = useState('');
  const decide = useDecideControl();
  const intent = useIntentKey();
  const heading = useRef<HTMLHeadingElement>(null);
  const conflict = decide.error instanceof ApiError && (decide.error.status === 409 || decide.error.status === 412);
  const again = usePaymentBlock(block.blockId, conflict);
  const note = again.data ? changedNote(again.data, new Date(), me) : null;
  // Nothing left for this person to lift: the block ended, or it was approved and they may not lift an approved one.
  const gone = again.data !== undefined && (again.data.status === 'LIFTED' || again.data.status === 'LAPSED' || whyNotLift(again.data, me) !== null);
  const who = customerCell(block);
  useEffect(() => heading.current?.focus(), []);

  const send = (e: FormEvent) => {
    e.preventDefault();
    if (reason.trim() === '' || decide.isPending) return;
    decide.mutate(
      { kind: 'block', id: block.blockId, version: again.data?.version ?? block.version, key: intent.key(), decision: 'reject', reason: reason.trim() },
      {
        onSuccess: () => {
          intent.done();
          onLifted();
        },
      },
    );
  };

  return (
    <div onKeyDown={(e) => e.key === 'Escape' && onCancel()} style={{ display: 'grid', gap: 14 }}>
      <div>
        <h2 className="sh" ref={heading} tabIndex={-1}>
          {t('blocks.liftTitle')}
        </h2>
        <p className="hint">{liftHint(block, blocks, new Date())}</p>
      </div>
      <div>
        <Kv k={t('blocks.colCustomer')}>{who.main}</Kv>
        <Kv k={t('blocks.colStopped')}>{stoppedWord(block)}</Kv>
        <Kv k={t('blocks.liftBlockedFor')}>{block.reason}</Kv>
      </div>
      <form onSubmit={send} style={{ display: 'grid', gap: 14 }}>
        <div className="field">
          <label htmlFor="lift-reason">{t(gone ? 'blocks.unsentReason' : 'blocks.liftReason')}</label>
          <textarea
            id="lift-reason"
            className="input"
            maxLength={200}
            value={reason}
            onChange={(e) => {
              intent.done();
              setReason(e.target.value);
            }}
          />
          {gone ? null : <span className="hint">{t('blocks.liftReasonHint')}</span>}
        </div>
        {note ? (
          <p role="alert" className="note" data-testid="block-changed">
            <Icon name="warn" size="sm" />
            <span>{note}</span>
          </p>
        ) : (
          <ProblemNote error={decide.error} testId="lift-problem" />
        )}
        {gone ? null : (
          <button type="submit" className="btn reject block" disabled={reason.trim() === '' || decide.isPending} data-testid="lift-send">
            {t('blocks.liftTitle')}
          </button>
        )}
        <button type="button" className={gone ? 'btn secondary block' : 'btn ghost'} onClick={onCancel}>
          {t(gone ? 'action.close' : 'action.cancel')}
        </button>
      </form>
    </div>
  );
}
