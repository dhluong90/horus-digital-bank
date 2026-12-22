import { useEffect, useRef, useState } from 'react';
import { ApiError } from '../../api/client';
import { sendPaymentStepUp, startStepUp, verifyStepUp } from '../../api/payeesApi';
import type { Money, StepUpChallenge } from '../../api/types';
import { MoneyInline } from '../../components/Money';
import { formatMoney } from '../../money';
import { AppBar, Dock } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { t } from '../../i18n';
import { noticeFor, retryAfterOf } from '../payacct/problems';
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
  const [problem, setProblem] = useState<{ title: string; body: string } | null>(null);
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
  return (
    <div className="view">
      <AppBar title={t(signing ? 'stepup.sign.title' : 'stepup.title')} onBack={onCancel} />
      <div className="content">
        <div className="oc stepup">
          <div className="terminus soft">
            <Icon name="shield" />
          </div>
          <p className="to">{t(signing ? 'stepup.sign.line' : 'stepup.line')}</p>
        </div>
        {signing ? (
          <dl className="panelcard signcard" aria-label={formatMoney(signing.amount)}>
            <div className="kv">
              <dt>{t('stepup.sign.amount')}</dt>
              <dd>
                <MoneyInline money={signing.amount} />
              </dd>
            </div>
            <div className="kv">
              <dt>{t('stepup.sign.to')}</dt>
              <dd>{signing.to}</dd>
            </div>
            {signing.account ? (
              <div className="kv">
                <dt>{t('stepup.sign.account')}</dt>
                <dd>{signing.account}</dd>
              </div>
            ) : null}
          </dl>
        ) : null}
        {problem ? (
          <div className="banner" role="alert">
            <Icon name="info" />
            <span>
              <b>{problem.title}</b>
              {blocked ? t('stepup.err.RATE.body', { seconds: String(secondsLeft) }) : problem.body}
            </span>
          </div>
        ) : null}
        {phase === 'ready' || phase === 'working' ? (
          codeMode ? (
            <form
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
              <button type="submit" className="btn primary codebtn" disabled={busy || blocked || code.trim() === ''}>
                {phase === 'working' ? t('stepup.working') : t('stepup.codeSend')}
              </button>
            </form>
          ) : null
        ) : null}
      </div>
      <Dock>
        {phase === 'expired' ? (
          <button type="button" className="btn primary" disabled={blocked} onClick={begin}>
            {t('stepup.again')}
          </button>
        ) : null}
        {phase === 'ready' || phase === 'working' ? (
          codeMode ? (
            challenge && canUseFaceId(challenge) ? (
              <button type="button" className="btn quiet" onClick={() => setCodeMode(false)}>
                {t('stepup.faceId')}
              </button>
            ) : null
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
    </div>
  );
}

/** Plain words for each step-up failure. Rate limits set the wait from Retry-After. */
function describe(e: unknown, setWait: (until: number) => void): { title: string; body: string } {
  if (e instanceof ApiError) {
    switch (e.code) {
      case 'STEP_UP_PROOF_INVALID':
        return { title: t('stepup.err.PROOF.title'), body: t('stepup.err.PROOF.body') };
      case 'STEP_UP_INVALID':
        return { title: t('stepup.err.INVALID.title'), body: t('stepup.err.INVALID.body') };
      case 'STEP_UP_RATE_LIMITED': {
        const s = retryAfterOf(e);
        if (s) setWait(Date.now() + s * 1000);
        return { title: t('stepup.err.RATE.title'), body: s ? t('stepup.err.RATE.body', { seconds: String(s) }) : t('stepup.err.RATE.noWait') };
      }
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
