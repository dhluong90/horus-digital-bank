import { useRef, useState } from 'react';
import { ApiError } from '../../api/client';
import { useReceipt, useRecallCase, useRequestRecall, type RecallCase } from '../../api/activityApi';
import { AppBar, Dock, ErrorBanner } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { MoneyInline } from '../../components/Money';
import { t, type MessageKey } from '../../i18n';
import { formatMoney } from '../../money';
import { noticeFor } from '../payacct/problems';
import { useTooMany } from '../payacct/useTooMany';
import { LoadError } from './LoadError';
import { methodLabel, clock, when } from './format';

/** The reasons a customer may give. The server holds the list per bank (MISTAKE, WRONG_AMOUNT, OTHER by default); the words are here. */
const REASONS = ['MISTAKE', 'WRONG_AMOUNT', 'OTHER'] as const;
const REFUSED_CODES = new Set(['RECALL_NOT_ALLOWED', 'RECALL_WINDOW_PASSED']);

/** Screen 15: choose why, send the request. One idempotency key per intent, so a repeat opens the first case. */
export function AskBack({ paymentId, onBack, onSent, onExisting }: { paymentId: string; onBack: () => void; onSent: () => void; onExisting: () => void }) {
  const receipt = useReceipt(paymentId);
  const send = useRequestRecall(paymentId);
  const [reason, setReason] = useState<string>(REASONS[0]);
  const [refused, setRefused] = useState(false);
  const [waitLine, setWaitLine] = useState<string | null>(null);
  const tooMany = useTooMany();
  const key = useRef(crypto.randomUUID());
  const p = receipt.data?.payment;

  const submit = () => {
    setRefused(false);
    setWaitLine(null);
    send.mutate(
      { reason, idempotencyKey: key.current },
      {
        onSuccess: onSent,
        onError: (e) => {
          if (e instanceof ApiError && e.code === 'RECALL_ALREADY_OPEN') return onExisting();
          // A different intent after a refusal gets a new key; the same intent retried keeps its key.
          if (e instanceof ApiError && REFUSED_CODES.has(e.code ?? '')) setRefused(true);
          setWaitLine(tooMany.lineFor(e));
        },
      },
    );
  };
  const failure = send.error && !(send.error instanceof ApiError && (REFUSED_CODES.has(send.error.code ?? '') || send.error.code === 'RECALL_ALREADY_OPEN')) ? noticeFor(send.error) : null;

  return (
    <div className="view">
      <AppBar title={t('ask.title')} onBack={onBack} />
      {receipt.isPending ? (
        <div className="content" role="status" aria-label={t('common.loading')}>
          <div className="skelrow" />
        </div>
      ) : receipt.isError || !p ? (
        <LoadError title={t('detail.error.title')} onRetry={() => void receipt.refetch()} />
      ) : (
        <>
          <div className="content">
            <div className="sthead">
              <span className="sttile soft">
                <Icon name="undo" />
              </span>
              <div>
                <h2>{p.amount ? t('ask.heading', { amount: formatMoney(p.amount) }) : t('ask.title')}</h2>
                <p>{t('ask.sub')}</p>
              </div>
            </div>
            <div className="amtcard">
              <div>
                <b>{p.payeeName ?? methodLabel(p.paymentType)}</b>
                <span>
                  {methodLabel(p.paymentType)} · {when(p.settledAt ?? p.createdAt)}
                </span>
              </div>
              {p.amount ? (
                <span className="amtbig">
                  <MoneyInline money={p.amount} />
                </span>
              ) : null}
            </div>
            <p className="caps" id="ask-why" style={{ marginTop: 20 }}>
              {t('ask.why')}
            </p>
            <div role="radiogroup" aria-labelledby="ask-why" className="opts-list">
              {REASONS.map((r) => (
                <button key={r} type="button" role="radio" aria-checked={reason === r} className={reason === r ? 'optrow on' : 'optrow'} onClick={() => setReason(r)}>
                  <span className={reason === r ? 'radio on' : 'radio'}>{reason === r ? <Icon name="check" /> : null}</span>
                  <span className="tx">
                    <b>{t(`ask.reason.${r}` as MessageKey)}</b>
                  </span>
                </button>
              ))}
            </div>
            <p className="hint hintrow">
              <Icon name="clock" />
              {t('ask.hint')}
            </p>
            {refused ? (
              <div className="banner" role="alert">
                <Icon name="info" />
                <span>
                  <b>{t('ask.refused.title')}</b>
                  {t('ask.refused.body')}
                </span>
              </div>
            ) : null}
            {failure ? <ErrorBanner>{waitLine ?? failure.body}</ErrorBanner> : null}
          </div>
          <Dock>
            <button type="button" className="btn primary" disabled={send.isPending || refused || tooMany.waiting} onClick={submit}>
              {send.isPending ? t('ask.sending') : t('ask.send')}
            </button>
          </Dock>
        </>
      )}
    </div>
  );
}

/** Screen 17: the request is in. One step on: see where it stands. */
export function RecallSent({ onSee, onDone }: { onSee: () => void; onDone: () => void }) {
  return (
    <div className="view">
      <div className="content">
        <div className="oc">
          <div className="terminus soft">
            <Icon name="check" />
          </div>
          <h2>{t('sent.title')}</h2>
          <p>{t('sent.body')}</p>
        </div>
      </div>
      <Dock>
        <button type="button" className="btn primary" onClick={onSee}>
          {t('sent.see')}
        </button>
        <button type="button" className="btn quiet" onClick={onDone}>
          {t('common.done')}
        </button>
      </Dock>
    </div>
  );
}

type Stage = 'open' | 'agreed' | 'refused';
const stageOf = (status: string): Stage => (status === 'ACCEPTED' ? 'agreed' : status === 'REFUSED' || status === 'REJECTED' ? 'refused' : 'open');
/** How many of the four steps are done: the next one is under way. */
const DONE_STEPS: Record<string, number> = { REQUESTED: 1, APPROVED: 2, SENT: 3, ACCEPTED: 4, REFUSED: 4, REJECTED: 4 };

/** Screens 18 to 20: the case in plain words. A refused case says nothing was returned and the payment stays as paid. */
export function RecallCaseView({ paymentId, known, onBack, onPayment, onDone }: { paymentId: string; known: RecallCase | undefined; onBack: () => void; onPayment: () => void; onDone: () => void }) {
  const q = useRecallCase(paymentId, true);
  const c = q.data ?? known;
  const receipt = useReceipt(paymentId);
  const p = receipt.data?.payment;
  const stage = c ? stageOf(c.status) : 'open';
  const done = c ? (DONE_STEPS[c.status] ?? 1) : 1;
  const steps: Array<[MessageKey, string]> = [
    ['case.step.sent', clock(c?.requestedAt)],
    ['case.step.team', ''],
    ['case.step.bank', ''],
    ['case.step.answer', clock(c?.answeredAt)],
  ];
  return (
    <div className="view">
      <AppBar title={t('case.title')} onBack={onBack} />
      {!c && q.isPending ? (
        <div className="content" role="status" aria-label={t('common.loading')}>
          <div className="skelrow" />
        </div>
      ) : !c ? (
        <LoadError title={t('detail.error.title')} onRetry={() => void q.refetch()} />
      ) : (
        <>
          <div className="content">
            <div className="sthead" role="status">
              <span className={stage === 'agreed' ? 'sttile moved' : 'sttile'}>
                <Icon name={stage === 'agreed' ? 'check' : stage === 'refused' ? 'x' : 'clock'} />
              </span>
              <div>
                <h2>{t(`case.${stage}.title` as MessageKey)}</h2>
                <p>{t(`case.${stage}.body` as MessageKey)}</p>
              </div>
            </div>
            {p ? (
              <div className="amtcard">
                <div>
                  <b>{p.payeeName ?? methodLabel(p.paymentType)}</b>
                  <span>
                    {methodLabel(p.paymentType)} · {when(p.settledAt ?? p.createdAt)}
                  </span>
                </div>
                {p.amount ? (
                  <span className="amtbig">
                    <MoneyInline money={p.amount} />
                  </span>
                ) : null}
              </div>
            ) : null}
            <ol className="tline" aria-label={t('case.title')}>
              {steps.map(([key, at], i) => (
                <li key={key} className={i < done ? 'done' : i === done ? 'now' : 'todo'}>
                  <b>{t(key)}</b>
                  {i < done && at ? <span>{at}</span> : null}
                </li>
              ))}
            </ol>
          </div>
          <Dock>
            <button type="button" className="btn primary" onClick={onPayment}>
              {t('case.see')}
            </button>
            <button type="button" className="btn quiet" onClick={onDone}>
              {t('common.done')}
            </button>
          </Dock>
        </>
      )}
    </div>
  );
}
