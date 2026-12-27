import { useState } from 'react';
import { ApiError } from '../../api/client';
import { useDecideRecall, useIntentKey, useRecallCase } from '../../api/queries';
import { useSession } from '../../auth/AuthContext';
import { Icon } from '../../components/Icon';
import { Panes } from '../../components/Shell';
import { FocusTitle, FourEyes, Kv, LoadError, ProblemNote, Skeleton, Status } from '../../components/parts';
import { SCOPE } from '../../config';
import { t } from '../../i18n';
import { customerLabel, word } from '../../labels';
import { navigate } from '../../router';
import { formatMoney } from '../../money';
import { formatWhen, formatWhenInline } from '../../time';
import { recallAnswerSentence, recallPayee, type ApprovalItem } from './model';
import type { OperatorRecall } from '../../api/queries';

/** The request itself: what the customer asks, in the same card on the open request and after someone else answered. */
function Asks({ r }: { r: OperatorRecall }) {
  const payee = recallPayee(r);
  return (
    <div className="card pad" data-testid="recall-asks">
      <div className="caps" style={{ marginBottom: 12 }}>
        {t('recall.asks')}
      </div>
      <Kv k={t('recall.payment')}>
        {r.amount ? t('recall.paymentValue', { amount: formatMoney(r.amount), payee }) : payee}
        {r.paymentType || r.paidAt ? <small>{[r.paymentType ? word('paymentType', r.paymentType) : '', r.paidAt ? formatWhen(r.paidAt) : ''].filter(Boolean).join(', ')}</small> : null}
      </Kv>
      <Kv k={t('recall.reason')}>{r.reason ? word('recall.reason', r.reason) : '—'}</Kv>
      <Kv k={t('recall.words')}>{r.evidence ? `“${r.evidence}”` : t('recall.noNote')}</Kv>
      <Kv k={t('recall.askedBy')}>
        {r.partyId ? customerLabel(r.partyId) : '—'}
        {r.requestedAt ? <small>{formatWhen(r.requestedAt)}</small> : null}
      </Kv>
    </div>
  );
}

/** A request for money back: read it, approve it, or turn it down with a reason. The API decides who may and what follows. */
export function RecallDetail({ item, own, unlisted, list, onDecided }: { item: ApprovalItem; own: boolean; /** Not in the list of what waits: read again by id. */ unlisted: boolean; list: React.ReactNode; onDecided: (verb: 'approve' | 'reject', sentence: string) => void }) {
  const me = useSession();
  const r = item.recall as OperatorRecall;
  const canDecide = me.scopes.has(item.decideScope) && me.scopes.has(SCOPE.recall);
  const decide = useDecideRecall();
  const intent = useIntentKey();
  const [turning, setTurning] = useState(false);
  const [reason, setReason] = useState('');
  const code = decide.error instanceof ApiError ? decide.error.code : undefined;
  const lost = code === 'RECALL_STATE_CONFLICT';
  const again = useRecallCase(item.id, lost || unlisted);
  // Read by id, a request can still wait although the list does not have it yet: then it is open for an answer. Until that is read, nobody can send one.
  const answered = again.data && again.data.status !== 'REQUESTED' ? again.data : undefined;
  const unread = unlisted && again.data === undefined;
  const ended = lost || (unlisted && answered !== undefined);
  const payee = recallPayee(r);
  const ownRefused = code === 'FOUR_EYES_REQUIRED';

  const send = (verb: 'approve' | 'reject') => {
    decide.mutate(
      { recallId: item.id, key: intent.key(), decision: verb, ...(verb === 'reject' ? { reason: reason.trim() } : {}) },
      {
        onSuccess: (answer) => {
          intent.done();
          onDecided(verb, recallAnswerSentence((answer as OperatorRecall | undefined)?.status ?? (verb === 'approve' ? 'APPROVED' : 'REJECTED'), payee));
        },
      },
    );
  };

  if (ended) {
    const now = answered;
    const turnedDown = now?.status === 'REJECTED';
    const byMe = now?.checkerId === me.subject;
    return (
      <Panes area="approvals" detail={item.typeLabel} list={list} side={<div />}>
        <div className="mh">
          <FocusTitle>{item.title}</FocusTitle>
          <p role="status" data-testid={lost ? 'lost-race' : 'decision-note'}>
            {t(lost ? 'recall.lostRace' : 'approvals.settled')}
          </p>
        </div>
        {again.error ? (
          <LoadError error={again.error} />
        ) : !now ? (
          <Skeleton rows={2} />
        ) : (
          <>
            <div className="card pad">
              <FourEyes
                ended
                preparedBy={{ name: customerLabel(r.partyId), when: now.requestedAt ? formatWhen(now.requestedAt) : '' }}
                preparedTitle={t('recall.asked')}
                second={{ state: turnedDown ? 'bad' : 'done', title: byMe ? t(turnedDown ? 'fe.turnedDownBy' : 'fe.approvedBy', { name: t('who.you') }) : t(turnedDown ? 'recall.colleagueTurnedDown' : 'recall.colleagueApproved'), sub: now.decidedAt ? formatWhen(now.decidedAt) : '' }}
              />
              {now.decisionReason ? (
                <div style={{ marginTop: 16 }}>
                  <Kv k={t('recall.reasonGiven')}>{now.decisionReason}</Kv>
                </div>
              ) : null}
              {turning && !byMe && reason.trim() !== '' ? (
                <div data-testid="unsent-reason" style={{ marginTop: 16, whiteSpace: 'pre-wrap' }}>
                  <Kv k={t('approvals.unsentReason')}>{reason.trim()}</Kv>
                </div>
              ) : null}
              <p style={{ marginTop: 16 }}>
                <button type="button" className="btn secondary" onClick={() => navigate('/approvals')}>
                  {t('approvals.back')}
                </button>
              </p>
            </div>
            <Asks r={now} />
          </>
        )}
      </Panes>
    );
  }

  const side = (
    <>
      <div>
        <h2 className="sh">{t(own ? 'approvals.yourRequest' : 'approvals.yourDecision')}</h2>
        {own || !canDecide ? null : <p className="hint">{t('approvals.yourDecisionSub')}</p>}
        {!own && !canDecide ? <p className="hint">{t('approvals.readOnlySub')}</p> : null}
      </div>
      <FourEyes
        preparedBy={{ name: customerLabel(r.partyId), when: r.requestedAt ? formatWhen(r.requestedAt) : '' }}
        preparedTitle={t('recall.asked')}
        second={{ state: 'wait', title: t(canDecide && !own ? 'fe.youDecide' : 'fe.checkerApproves'), sub: canDecide && !own ? t('fe.now') : t('fe.waiting') }}
      />
      {own || ownRefused ? (
        <p className="hint" data-testid="own-note">
          {t('recall.own')}
        </p>
      ) : null}
      {canDecide && !own && !turning ? (
        <div style={{ display: 'grid', gap: 12 }}>
          <button type="button" className="btn primary block" disabled={decide.isPending || unread} onClick={() => send('approve')} data-testid="approve">
            <Icon name="check" size="sm" />
            {t('action.approve')}
          </button>
          <button type="button" className="btn reject block" disabled={decide.isPending} onClick={() => setTurning(true)} data-testid="reject">
            <Icon name="x" size="sm" />
            {t('recall.turnDown')}
          </button>
        </div>
      ) : null}
      {canDecide && !own && turning ? (
        <form
          style={{ display: 'grid', gap: 12 }}
          onKeyDown={(e) => e.key === 'Escape' && setTurning(false)}
          onSubmit={(e) => {
            e.preventDefault();
            if (reason.trim() !== '') send('reject');
          }}
        >
          <div className="field">
            <label htmlFor="turn-reason">{t('recall.turnReason')}</label>
            {/* eslint-disable-next-line jsx-a11y/no-autofocus -- the person just chose to turn it down: the reason is the next thing they type */}
            <textarea
              id="turn-reason"
              className="input"
              maxLength={500}
              autoFocus
              value={reason}
              onChange={(e) => {
                intent.done();
                setReason(e.target.value);
              }}
            />
            <span className="hint">{t('recall.turnReasonHint')}</span>
          </div>
          <div className="field">
            <span className="flabel">{t('recall.customerReads')}</span>
            <div className="note" data-testid="customer-reads">
              <span>
                <b style={{ display: 'block' }}>{t('recall.customerReadsTitle')}</b>
                {t('recall.customerReadsText')}
              </span>
            </div>
          </div>
          <button type="submit" className="btn reject block" disabled={decide.isPending || unread || reason.trim() === ''} data-testid="reject-send">
            {t('recall.turnDown')}
          </button>
          <button type="button" className="btn ghost" onClick={() => setTurning(false)}>
            {t('action.cancel')}
          </button>
        </form>
      ) : null}
      {unread && again.error ? <LoadError error={again.error} /> : null}
      {code === 'FOUR_EYES_IDENTITY_UNKNOWN' ? (
        <div className="note stop" role="alert" data-testid="decision-problem">
          <Icon name="lock" />
          <span>{t('recall.identityUnknown')}</span>
        </div>
      ) : ownRefused ? null : (
        <ProblemNote error={decide.error} testId="decision-problem" />
      )}
    </>
  );

  return (
    <Panes area="approvals" detail={item.typeLabel} list={list} side={side}>
      <div className="mh">
        <h1>{item.title}</h1>
        <p>{t('approvals.recallSub', { when: formatWhenInline(item.preparedAt) })}</p>
      </div>
      <Asks r={r} />
      {canDecide && !own ? (
        <div className="card pad">
          <div className="caps" style={{ marginBottom: 8 }}>
            {t('recall.after')}
          </div>
          <ul className="check-list" style={{ listStyle: 'none', display: 'grid', gap: 8 }}>
            {(['recall.after.1', 'recall.after.2', 'recall.after.3'] as const).map((k) => (
              <li key={k} style={{ display: 'flex', gap: 12 }}>
                <Icon name="check" size="sm" />
                {t(k, { payee })}
              </li>
            ))}
          </ul>
        </div>
      ) : own ? null : (
        <Status tone="idle">{t('approvals.readOnly')}</Status>
      )}
    </Panes>
  );
}
