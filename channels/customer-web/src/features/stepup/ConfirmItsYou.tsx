import { useEffect, useRef, useState } from 'react';
import { ApiError, isTooMany, isUnknown, NotSentError } from '../../api/client';
import { sendPaymentStepUp, startStepUp, verifyStepUp } from '../../api/payeesApi';
import type { StepUpChallenge } from '../../api/types';
import { MoneyInline } from '../../components/Money';
import { formatMoney } from '../../money';
import { Dock, JRow, JourneyView } from '../../components/Chrome';
import { t } from '../../i18n';
import type { Doing } from '../payacct/problems';
import { useAttempt } from '../payacct/useAttempt';
import { coverRows, hasDetails, type Cover } from '../confirm/cover';
import { canUseFaceId, faceIdProof } from './proof';

interface Props {
  action: string;
  binding: Record<string, string>;
  /** What is confirmed, in place of the general sentence. */
  line?: string;
  /** Set when the server asked for signing: the sheet then shows what the approval covers. Never says why it was asked. */
  signing?: Cover;
  /** Any other code on a payment: the same rows under the plain title, so the customer sees what the code is for. */
  cover?: Cover;
  /**
   * A payment's sheet (`doing` "payment" or "schedule") takes no code, and starts no step-up, until it shows the amount and the payee.
   * While they are read, `reading` is true; after a failed read, `reread` is offered as "Try again". `by` is the time left to confirm,
   * as the customer reads it, kept on screen while the details are missing so an expiry is never hidden.
   */
  reading?: boolean;
  reread?: () => void;
  by?: string;
  /** What the guarded request does, for the words when it fails. */
  doing?: Exclude<Doing, 'check'>;
  /**
   * Runs the guarded request with the one-time token and the key to send it under; resolve when it is done, or handled by
   * the screen. A rejection is shown here. After a wait or a lost answer it is called again with the same token and key.
   * `left` is aborted when the customer leaves the sheet: nothing more may be sent after that.
   */
  onToken: (token: string, idempotencyKey: string, left: AbortSignal) => Promise<void>;
  onCancel: () => void;
  /** The bank says what was shown has changed (409 CASE_CHANGED): nothing was started. The screen that showed it shows it again. */
  onCaseChanged?: () => void;
  /** The payment is not waiting for this confirmation (409 PAYMENT_NOT_PENDING): the screen shows how it stands instead. */
  onNotPending?: () => void;
  /** This phone was set up too recently to confirm the payment, which keeps waiting. `opensAt` is empty when the bank gives no time. */
  onPhoneTooNew?: (opensAt: string) => void;
}

interface Problem {
  title: string;
  body: string;
}

/** A confirmation the bank accepted, with the key of the one request it is for. */
interface Confirmed {
  token: string;
  key: string;
}

/** `held`: confirmed, but the request itself has to be sent again. */
type Phase = 'starting' | 'ready' | 'working' | 'expired' | 'held';

const delay = (ms: number) => new Promise((r) => setTimeout(r, ms));

const isNotPending = (e: unknown): boolean => e instanceof ApiError && e.code === 'PAYMENT_NOT_PENDING';

/** The bank's code for a phone that was set up too recently (#716). */
const PHONE_TOO_NEW = 'DEVICE_NOT_ALLOWED_YET';
const isPhoneTooNew = (e: unknown): e is ApiError => e instanceof ApiError && e.code === PHONE_TOO_NEW;
const opensAtOf = (e: ApiError): string => (Number.isFinite(Date.parse(e.problem.opensAt ?? '')) ? (e.problem.opensAt ?? '') : '');

/** Few and spread out: every try counts towards the limit on what this device may send in a minute. */
const PENDING_WAITS_MS = [1000, 3000, 6000, 10_000];

/** The payment is PENDING_AUTH a moment after it starts; until then the answer is 409 PAYMENT_NOT_PENDING. */
export async function deliverToPayment(paymentId: string, token: string, idempotencyKey: string, left?: AbortSignal): Promise<void> {
  for (let attempt = 0; ; attempt++) {
    try {
      return await sendPaymentStepUp(paymentId, token, idempotencyKey);
    } catch (e) {
      const wait = PENDING_WAITS_MS[attempt];
      if (!isNotPending(e) || wait === undefined) throw e;
      await delay(wait);
      if (left?.aborted) throw e;
    }
  }
}

/** "Confirm it's you" (screens 22, 43, 48). The server decided it is needed; this screen only gets the proof. */
export function ConfirmItsYou({ action, binding, line, signing, cover, reading = false, reread, by, doing = 'change', onToken, onCancel, onCaseChanged, onNotPending, onPhoneTooNew }: Props) {
  const [phase, setPhase] = useState<Phase>('starting');
  const [challenge, setChallenge] = useState<StepUpChallenge | null>(null);
  const [problem, setProblem] = useState<Problem | null>(null);
  const [code, setCode] = useState('');
  const [codeMode, setCodeMode] = useState(false);
  const [confirmed, setConfirmed] = useState<Confirmed | null>(null);
  /** The guarded request has left, so leaving the sheet no longer cancels it. */
  const [sent, setSent] = useState(false);
  // Confirming sends nothing by itself. Saving a payee is offered on the receipt of a payment that did go through, so
  // "nothing was sent" is not said there.
  const saving = doing === 'save';
  const proving = useAttempt(saving ? 'save' : 'check');
  const command = useAttempt(doing);
  const bindingRef = useRef(binding);
  const phaseRef = useRef(phase);
  phaseRef.current = phase;
  const left = useRef(new AbortController());
  const shown = signing ?? cover;
  const paying = doing === 'payment' || doing === 'schedule';
  const ready = !paying || hasDetails(shown);
  const started = useRef(false);
  useEffect(() => {
    const open = (left.current = new AbortController());
    return () => open.abort();
  }, []);

  /** Nothing more is sent after this, whatever answer is still on its way. */
  const leave = () => {
    left.current.abort();
    onCancel();
  };

  /** Shows why the confirmation failed; the step-up refusals have their own words. */
  const explain = (e: unknown) => {
    const own = describe(e, saving ? '' : t('stepup.err.nothing'));
    setProblem(own);
    if (!own) proving.fail(e);
  };

  const begin = () => {
    setPhase('starting');
    setProblem(null);
    setConfirmed(null);
    setSent(false);
    proving.clear();
    command.dismiss();
    setCode('');
    const { signal } = left.current;
    startStepUp(action, bindingRef.current, crypto.randomUUID()).then(
      (c) => {
        if (signal.aborted) return;
        setChallenge(c);
        setCodeMode(!canUseFaceId(c));
        setPhase('ready');
      },
      (e: unknown) => {
        if (signal.aborted) return;
        if (onCaseChanged && e instanceof ApiError && e.code === 'CASE_CHANGED') return onCaseChanged();
        if (onNotPending && isNotPending(e)) return onNotPending();
        if (onPhoneTooNew && isPhoneTooNew(e)) return onPhoneTooNew(opensAtOf(e));
        explain(e);
        setPhase('expired');
      },
    );
  };

  // No step-up is started, and no code is sent, before the sheet can show what it is for.
  useEffect(() => {
    if (!ready || started.current) return;
    started.current = true;
    begin();
  }, [ready]); // eslint-disable-line react-hooks/exhaustive-deps

  // The challenge has an end time; after it the only way forward is to start again, unless it was already accepted.
  useEffect(() => {
    if (!challenge) return;
    const ms = Date.parse(challenge.expiresAt) - Date.now();
    if (!Number.isFinite(ms)) return;
    const id = setTimeout(() => {
      if (phaseRef.current !== 'ready') return;
      setProblem({ title: t('stepup.err.EXPIRED.title'), body: t('stepup.err.EXPIRED.body', { nothing: saving ? '' : t('stepup.err.nothing') }) });
      setPhase('expired');
    }, Math.max(ms, 0));
    return () => clearTimeout(id);
  }, [challenge, saving]);

  /** Sends the guarded request. The code is spent by now, so a retry sends this again and never the code. */
  const send = async (c: Confirmed) => {
    setPhase('working');
    setProblem(null);
    setSent(true);
    command.clear();
    try {
      await onToken(c.token, c.key, left.current.signal);
    } catch (e) {
      if (left.current.signal.aborted) return;
      if (onNotPending && isNotPending(e)) return onNotPending();
      if (onPhoneTooNew && isPhoneTooNew(e)) return onPhoneTooNew(opensAtOf(e));
      if (isTooMany(e) || isUnknown(e) || e instanceof NotSentError) {
        command.fail(e);
        setConfirmed(c);
        return setPhase('held');
      }
      // Refused, or the confirmation ran out: only a new one helps.
      const own = describe(e, '');
      setProblem(own);
      if (!own) command.fail(e);
      setConfirmed(null);
      setSent(false);
      setPhase('expired');
    }
  };

  const confirm = async (getProof: () => Promise<string>) => {
    if (!challenge) return;
    setPhase('working');
    setProblem(null);
    proving.clear();
    const { signal } = left.current;
    let token: string;
    try {
      const proof = await getProof();
      if (signal.aborted) return;
      token = (await verifyStepUp(challenge.challengeId, proof, crypto.randomUUID())).stepUpToken;
    } catch (e) {
      if (signal.aborted) return;
      explain(e);
      // A locked field would keep showing the code that was not taken.
      if (isTooMany(e)) setCode('');
      const over = e instanceof ApiError && ['STEP_UP_EXPIRED', 'STEP_UP_LOCKED', 'STEP_UP_NOT_FOUND', 'STEP_UP_ALREADY_VERIFIED'].includes(e.code ?? '');
      return setPhase(over ? 'expired' : 'ready');
    }
    // Left while the code was being checked: the token is dropped here and the request never goes out.
    if (signal.aborted) return;
    await send({ token, key: crypto.randomUUID() });
  };

  const notice = problem ?? command.notice ?? proving.notice;
  const busy = phase === 'working' || phase === 'starting';
  const blocked = proving.waiting || command.waiting;
  const asking = !confirmed && (phase === 'ready' || phase === 'working');
  const dock = (
<Dock>
        {phase === 'expired' ? (
          <button type="button" className="btn primary" disabled={blocked} onClick={begin}>
            {t('stepup.again')}
          </button>
        ) : null}
        {confirmed && (phase === 'held' || phase === 'working') ? (
          <button type="button" className="btn primary" disabled={busy || blocked} onClick={() => void send(confirmed)}>
            {phase === 'working' ? t('stepup.working') : t('common.retry')}
          </button>
        ) : null}
        {asking ? (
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
        <button type="button" className="btn quiet" onClick={leave}>
          {t(confirmed || sent ? 'stepup.close' : 'stepup.cancel')}
        </button>
      </Dock>
  );

  if (!ready) {
    return (
      <JourneyView
        title={t(signing ? 'stepup.sign.title' : 'stepup.title')}
        onBack={leave}
        sheetClass="stepsheet"
        after={
          <Dock>
            {reading ? (
              <button type="button" className="btn primary" disabled>
                {t('stepup.starting')}
              </button>
            ) : reread ? (
              <button type="button" className="btn primary" onClick={reread}>
                {t('common.retry')}
              </button>
            ) : null}
            <button type="button" className="btn quiet" onClick={leave}>
              {t('stepup.cancel')}
            </button>
          </Dock>
        }
      >
        {reading ? (
          <p className="steplead" role="status">
            {t('stepup.details.loading')}
          </p>
        ) : (
          <div className="stepnote" role="alert">
            <h2>{t('stepup.details.title')}</h2>
            <p>{t('stepup.details.body')}</p>
          </div>
        )}
        {by ? <p className="hint">{t('waiting.by', { time: by })}</p> : null}
      </JourneyView>
    );
  }

  return (
    <JourneyView
      title={t(signing ? 'stepup.sign.title' : 'stepup.title')}
      onBack={leave}
      sheetClass="stepsheet"
      after={dock}
    >
        {signing || !confirmed ? <p className="steplead">{signing ? t('stepup.sign.line') : (line ?? t('stepup.line'))}</p> : null}
        {shown ? (
          <dl className="jrows" aria-label={formatMoney(shown.amount)}>
            <JRow label={t('stepup.sign.amount')}>
              <MoneyInline money={shown.amount} />
            </JRow>
            {coverRows(shown).map((r) => (
              <JRow key={r.key} label={t(`stepup.sign.${r.key === 'firstDay' ? 'when' : r.key}`)}>
                {r.value}
              </JRow>
            ))}
          </dl>
        ) : null}
        {shown?.first ? <p className="hint">{t('stepup.firstPayment')}</p> : null}
        {notice ? (
          <div className="stepnote" role="alert">
            {notice.title ? <h2>{notice.title}</h2> : null}
            <p>{notice.body}</p>
          </div>
        ) : null}
        {asking ? (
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

/** Plain words for each step-up refusal; null for anything the shared words cover. */
function describe(e: unknown, nothing: string): Problem | null {
  // The device could not give a proof, so no request was made.
  if (e instanceof DOMException || (e instanceof Error && e.message === 'no-passkey')) return { title: t('stepup.err.PROOF.title'), body: t('stepup.err.NOFACE.body') };
  if (!(e instanceof ApiError) || isTooMany(e)) return null;
  switch (e.code) {
    case 'STEP_UP_PROOF_INVALID':
      return { title: t('stepup.err.PROOF.title'), body: t('stepup.err.PROOF.body', { nothing }) };
    case 'STEP_UP_INVALID':
      return { title: t('stepup.err.INVALID.title'), body: t('stepup.err.INVALID.body') };
    case 'STEP_UP_EXPIRED':
    case 'STEP_UP_NOT_FOUND':
    case 'STEP_UP_ALREADY_VERIFIED':
      return { title: t('stepup.err.EXPIRED.title'), body: t('stepup.err.EXPIRED.body', { nothing }) };
    case 'STEP_UP_LOCKED':
      return { title: t('stepup.err.LOCKED.title'), body: t('stepup.err.LOCKED.body', { nothing }) };
    case 'STEP_UP_CUSTOMER_LOCKED':
      return { title: t('stepup.err.CUSTOMER_LOCKED.title'), body: t('stepup.err.CUSTOMER_LOCKED.body') };
    default:
      return null;
  }
}
