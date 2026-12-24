import { useEffect, useRef, useState } from 'react';
import { ApiError } from '../../api/client';
import { sendPaymentStepUp, startStepUp, verifyStepUp } from '../../api/payeesApi';
import type { Money, StepUpChallenge } from '../../api/types';
import { MoneyInline } from '../../components/Money';
import { formatMoney } from '../../money';
import { Dock, JRow, JourneyView } from '../../components/Chrome';
import { t } from '../../i18n';
import { isTooMany, noticeFor, retryAfterOf } from '../payacct/problems';
import { canUseFaceId, faceIdProof } from './proof';

interface Props {
  action: string;
  binding: Record<string, string>;
  /** Set when the server asked for signing: the sheet then shows what the approval covers. Never says why it was asked. */
  signing?: { amount: Money; to: string; account?: string };
  /** Receives the one-time token; resolve when the guarded request has used it. A rejection is shown here. */
  onToken: (token: string) => Promise<void>;
  onCancel: () => void;
  /** The bank says what was shown has changed (409 CASE_CHANGED): nothing was started. The screen that showed it shows it again. */
  onCaseChanged?: () => void;
}

interface StepProblem {
  title: string;
  body: string;
  /** The bank said how long to wait. */
  timed?: boolean;
}

type Phase = 'starting' | 'ready' | 'working' | 'expired';

const delay = (ms: number) => new Promise((r) => setTimeout(r, ms));

/** The payment is PENDING_AUTH a moment after it starts; until then the answer is 409 PAYMENT_NOT_PENDING. */
export async function deliverToPayment(paymentId: string, token: string): Promise<void> {
  const key = crypto.randomUUID();
  for (let attempt = 0; ; attempt++) {
    try {
      return await sendPaymentStepUp(paymentId, token, key);
    } catch (e) {
      const waiting = e instanceof ApiError && e.code === 'PAYMENT_NOT_PENDING';
      if (!waiting || attempt >= 20) throw e;
      await delay(1000);
    }
  }
}

/** "Confirm it's you" (screens 22, 43, 48). The server decided it is needed; this screen only gets the proof. */
export function ConfirmItsYou({ action, binding, signing, onToken, onCancel, onCaseChanged }: Props) {
  const [phase, setPhase] = useState<Phase>('starting');
  const [challenge, setChallenge] = useState<StepUpChallenge | null>(null);
  const [problem, setProblem] = useState<StepProblem | null>(null);
  const [code, setCode] = useState('');
  const [codeMode, setCodeMode] = useState(false);
  const [waitUntil, setWaitUntil] = useState<number>(0);
  const [, tick] = useState(0);
  const startKey = useRef(crypto.randomUUID());
  const bindingRef = useRef(binding);

  const begin = () => {
    setPhase('starting');
    setProblem(null);
    setCode('');
    startKey.current = crypto.randomUUID();
    startStepUp(action, bindingRef.current, startKey.current).then(
      (c) => {
        setChallenge(c);
        setCodeMode(!canUseFaceId(c));
        setPhase('ready');
      },
      (e: unknown) => {
        if (onCaseChanged && e instanceof ApiError && e.code === 'CASE_CHANGED') return onCaseChanged();
        setProblem(describe(e, setWaitUntil));
        setPhase('expired');
      },
    );
  };

  useEffect(begin, []); // eslint-disable-line react-hooks/exhaustive-deps

  // The challenge has an end time; after it the only way forward is to start again.
  useEffect(() => {
    if (!challenge) return;
    const ms = Date.parse(challenge.expiresAt) - Date.now();
    if (!Number.isFinite(ms)) return;
    const id = setTimeout(() => {
      setProblem({ title: t('stepup.err.EXPIRED.title'), body: t('stepup.err.EXPIRED.body') });
      setPhase('expired');
    }, Math.max(ms, 0));
    return () => clearTimeout(id);
  }, [challenge]);

  // A visible countdown while the server asks us to wait.
  useEffect(() => {
    if (waitUntil <= Date.now()) return;
    const id = setInterval(() => {
      tick((n) => n + 1);
      if (Date.now() >= waitUntil) clearInterval(id);
    }, 500);
    return () => clearInterval(id);
  }, [waitUntil]);

  // A locked field would keep showing the code that was refused.
  useEffect(() => {
    if (waitUntil > 0) setCode('');
  }, [waitUntil]);

  const secondsLeft = Math.max(0, Math.ceil((waitUntil - Date.now()) / 1000));

  const confirm = async (getProof: () => Promise<string>) => {
    if (!challenge) return;
    setPhase('working');
    setProblem(null);
    try {
      const proof = await getProof();
      const verified = await verifyStepUp(challenge.challengeId, proof, crypto.randomUUID());
      await onToken(verified.stepUpToken);
    } catch (e) {
      if (e instanceof ApiError && ['STEP_UP_EXPIRED', 'STEP_UP_LOCKED', 'STEP_UP_NOT_FOUND', 'STEP_UP_ALREADY_VERIFIED'].includes(e.code ?? '')) {
        setProblem(describe(e, setWaitUntil));
        setPhase('expired');
        return;
      }
      setProblem(describe(e, setWaitUntil));
      setPhase('ready');
    }
  };

  const busy = phase === 'working' || phase === 'starting';
  const blocked = secondsLeft > 0;
  const dock = (
<Dock>
        {phase === 'expired' ? (
          <button type="button" className="btn primary" disabled={blocked} onClick={begin}>
            {t('stepup.again')}
          </button>
        ) : null}
        {phase === 'ready' || phase === 'working' ? (
          codeMode ? (
            <>
              <button type="submit" form="stepup-form" className="btn primary" disabled={busy || blocked || code.trim() === ''}>
                {phase === 'working' ? t('stepup.working') : t('stepup.codeSend')}
              </button>
              {challenge && canUseFaceId(challenge) ? (
                <button type="button" className="btn quiet" onClick={() => setCodeMode(false)}>
                  {t('stepup.faceId')}
                </button>
              ) : null}
            </>
          ) : (
            <>
              <button
                type="button"
                className="btn primary"
                disabled={busy || blocked}
                onClick={() => challenge && void confirm(() => faceIdProof(challenge))}
              >
                {phase === 'working' ? t('stepup.working') : t(signing ? 'stepup.sign.faceId' : 'stepup.faceId')}
              </button>
              <button type="button" className="btn quiet" onClick={() => setCodeMode(true)}>
                {t('stepup.useCode')}
              </button>
            </>
          )
        ) : null}
        {phase === 'starting' ? (
          <button type="button" className="btn primary" disabled>
            {t('stepup.starting')}
          </button>
        ) : null}
        <button type="button" className="btn quiet" onClick={onCancel}>
          {t('stepup.cancel')}
        </button>
      </Dock>
  );

  return (
    <JourneyView
      title={t(signing ? 'stepup.sign.title' : 'stepup.title')}
      onBack={onCancel}
      sheetClass="stepsheet"
      after={dock}
    >
        <p className="steplead">{t(signing ? 'stepup.sign.line' : 'stepup.line')}</p>
        {signing ? (
          <dl className="jrows" aria-label={formatMoney(signing.amount)}>
            <JRow label={t('stepup.sign.amount')}>
              <MoneyInline money={signing.amount} />
            </JRow>
            <JRow label={t('stepup.sign.to')}>{signing.to}</JRow>
            {signing.account ? <JRow label={t('stepup.sign.account')}>{signing.account}</JRow> : null}
          </dl>
        ) : null}
        {problem ? (
          <div className="stepnote" role="alert">
            <h2>{problem.title}</h2>
            {/* The wait is read out once, when it starts, and once when it is over; the seconds in between only show. */}
            {blocked ? (
              <p aria-live="off">{t('stepup.err.RATE.body', { seconds: String(secondsLeft) })}</p>
            ) : (
              <p>{problem.timed ? t('stepup.err.RATE.over') : problem.body}</p>
            )}
          </div>
        ) : null}
        {phase === 'ready' || phase === 'working' ? (
          codeMode ? (
            <form
              id="stepup-form"
              className="codeform"
              onSubmit={(e) => {
                e.preventDefault();
                void confirm(() => Promise.resolve(code.trim()));
              }}
            >
              <label className="caps" htmlFor="stepup-code">
                {t('stepup.code')}
              </label>
              <div className="field">
                <input id="stepup-code" inputMode="numeric" autoComplete="one-time-code" aria-describedby="stepup-code-hint" value={code} onChange={(e) => setCode(e.target.value)} />
              </div>
              <p id="stepup-code-hint" className="hint">
                {t('stepup.codeHint')}
              </p>
            </form>
          ) : null
        ) : null}
    </JourneyView>
  );
}

/** Plain words for each step-up failure. Rate limits set the wait from Retry-After. */
function describe(e: unknown, setWait: (until: number) => void): StepProblem {
  if (isTooMany(e)) {
    const s = retryAfterOf(e);
    if (s) setWait(Date.now() + s * 1000);
    return { title: t('stepup.err.RATE.title'), body: s ? t('stepup.err.RATE.body', { seconds: String(s) }) : t('stepup.err.RATE.noWait'), timed: s !== null };
  }
  if (e instanceof ApiError) {
    switch (e.code) {
      case 'STEP_UP_PROOF_INVALID':
        return { title: t('stepup.err.PROOF.title'), body: t('stepup.err.PROOF.body') };
      case 'STEP_UP_INVALID':
        return { title: t('stepup.err.INVALID.title'), body: t('stepup.err.INVALID.body') };
      case 'STEP_UP_EXPIRED':
      case 'STEP_UP_NOT_FOUND':
      case 'STEP_UP_ALREADY_VERIFIED':
      case 'PAYMENT_NOT_PENDING':
        return { title: t('stepup.err.EXPIRED.title'), body: t('stepup.err.EXPIRED.body') };
      case 'STEP_UP_LOCKED':
        return { title: t('stepup.err.LOCKED.title'), body: t('stepup.err.LOCKED.body') };
      case 'STEP_UP_CUSTOMER_LOCKED':
        return { title: t('stepup.err.CUSTOMER_LOCKED.title'), body: t('stepup.err.CUSTOMER_LOCKED.body') };
      default: {
        const n = noticeFor(e);
        return { title: n.title, body: n.body };
      }
    }
  }
  if (e instanceof Error && e.message === 'no-passkey') return { title: t('stepup.err.PROOF.title'), body: t('stepup.err.NOFACE.body') };
  if (e instanceof DOMException) return { title: t('stepup.err.PROOF.title'), body: t('stepup.err.NOFACE.body') };
  const n = noticeFor(e);
  return { title: n.title, body: n.body };
}
