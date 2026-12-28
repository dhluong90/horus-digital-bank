import { ApiError, isTooMany, isUnknown, NotSentError } from '../../api/client';
import { t, type MessageKey } from '../../i18n';

/** What to tell the customer. `wait` is grey (not their mistake), `error` is red (something must change). */
export interface Notice {
  title: string;
  body: string;
  tone: 'wait' | 'error';
}

/** A notice on one line, for screens that show a failure under what the customer entered. */
export const lineOf = (n: Notice): string => (n.title ? `${n.title}. ${n.body}` : n.body);

/**
 * What the customer was doing, because the same failure means different things. A `check` sends nothing. For the others an
 * answer that never came leaves the result open; each says where to look, and that trying again is safe where the key is kept.
 */
export type Doing = 'check' | 'payment' | 'order' | 'schedule' | 'answer' | 'save' | 'change';

/** An hour at most: a wait longer than that is a fault, not something to ask of a customer. */
const MAX_WAIT_SECONDS = 3600;

/** Whole seconds to wait after a rate limit; null when the bank did not say. */
export function retryAfterOf(e: unknown): number | null {
  const v = e instanceof ApiError && isTooMany(e) ? e.problem.retryAfterSeconds : undefined;
  return typeof v === 'number' && v > 0 ? Math.min(Math.ceil(v), MAX_WAIT_SECONDS) : null;
}

function waitWords(seconds: number | null): string {
  if (seconds === null) return t('err.tooMany.wait');
  if (seconds === 1) return t('err.tooMany.second');
  return seconds <= 90 ? t('err.tooMany.seconds', { seconds: String(seconds) }) : t('err.tooMany.minutes', { minutes: String(Math.ceil(seconds / 60)) });
}

const UNKNOWN_BODY: Record<Exclude<Doing, 'check'>, MessageKey> = {
  payment: 'err.unknown.payment',
  order: 'err.unknown.order',
  schedule: 'err.unknown.schedule',
  answer: 'err.unknown.answer',
  save: 'err.unknown.save',
  change: 'err.unknown.change',
};
/** Where to look before starting over. */
const LOOK_FIRST: Partial<Record<Doing, MessageKey>> = { payment: 'err.look.payment', order: 'err.look.payment', schedule: 'err.look.schedule' };

interface Past {
  /** An earlier try at the same thing had no answer, so it may have gone through. */
  unsure?: boolean;
  /** The wait after a rate limit has passed. */
  waited?: boolean;
}

/** Maps an API or network failure to the plain wording of the design. Codes never reach the screen. */
export function noticeFor(e: unknown, doing: Doing, { unsure = false, waited = false }: Past = {}): Notice {
  const make = (title: MessageKey, body: MessageKey, tone: Notice['tone']): Notice => ({ title: t(title), body: t(body), tone });
  if (isTooMany(e)) {
    // Speaks about this try only: an earlier one may have been accepted while its answer was lost.
    const look = unsure ? LOOK_FIRST[doing] : undefined;
    // A saved payee is offered on the receipt of a payment that did go through, so "this try" would be misread there.
    const lead = doing === 'save' ? [] : [t('err.tooMany.lead')];
    return { title: t('err.tooMany.title'), body: [...lead, waited ? t('err.tooMany.over') : waitWords(retryAfterOf(e)), ...(look ? [t(look)] : [])].join(' '), tone: 'wait' };
  }
  // The key was used with other details: the first try may have gone through, so the customer is sent to look, never told it failed.
  if (doing !== 'check' && e instanceof ApiError && e.code === 'IDEMPOTENCY_KEY_REUSE_MISMATCH') {
    return make('err.checking.title', doing === 'schedule' ? 'err.checking.schedule' : 'err.checking.payment', 'wait');
  }
  if (doing !== 'check' && (isUnknown(e) || (unsure && e instanceof NotSentError))) {
    return make(e instanceof NotSentError ? 'err.offline.title' : 'err.unknown.title', UNKNOWN_BODY[doing], 'wait');
  }
  if (!(e instanceof ApiError)) return make('err.offline.title', 'err.offline.body', 'wait');
  const status = e.problem.status;
  switch (e.code) {
    case 'NAME_CHECK_TIMEOUT':
    case 'NAME_CHECK_UNAVAILABLE':
      return make('err.nameFailed.title', doing === 'check' || unsure ? 'err.nameFailed.body' : 'err.nameFailed.notSent', 'wait');
    case 'ACCOUNT_NAME_UNAVAILABLE':
      return make('err.noAccount.title', 'err.noAccount.body', 'error');
    case 'PROXY_NOT_FOUND':
      return make('err.proxyNotFound.title', 'err.proxyNotFound.body', 'error');
    case 'QR_PAYLOAD_INVALID':
      return make('err.qrBad.title', 'err.qrBad.body', 'error');
    case 'QR_PROXY_TYPE_UNSUPPORTED':
    case 'PAYMENT_METHOD_UNKNOWN':
      return make('err.qrType.title', 'err.qrType.body', 'error');
    case 'QR_EXPIRED':
      return make('err.qrExpired.title', 'err.qrExpired.body', 'error');
    case 'NAME_CHECK_REQUIRED':
    case 'PROXY_LOOKUP_MISMATCH':
    case 'PROXY_LOOKUP_NOT_FOUND':
    case 'PROXY_LOOKUP_ALREADY_CONFIRMED':
    case 'PROXY_LOOKUP_EXPIRED':
      return make('err.lookupGone.title', 'err.lookupGone.body', 'error');
    case 'PROXY_ALREADY_REGISTERED':
      return make('err.regHere.title', 'err.regHere.body', 'error');
    case 'PROXY_REGISTERED_AT_OTHER_BANK':
      return make('err.regElsewhere.title', 'err.regElsewhere.body', 'error');
    case 'PROXY_NOT_OWNED':
      return make('err.regNotOwned.title', 'err.regNotOwned.body', 'error');
    case 'PROXY_REGISTRATION_REFUSED':
    case 'PROXY_TYPE_NOT_SUPPORTED':
      return make('err.regRefused.title', 'err.regRefused.body', 'error');
    case 'VALIDATION_FAILED':
      return make('err.validation.title', 'err.validation.body', 'error');
    case 'HUB_UNAVAILABLE':
    case 'SERVICE_UNAVAILABLE':
    case 'CORE_UNAVAILABLE':
      return make('err.unavailable.title', 'err.unavailable.body', 'wait');
    default:
      if (doing !== 'check') return make('err.server.title', 'err.refused.body', 'wait');
      return status === 503 ? make('err.unavailable.title', 'err.unavailable.body', 'wait') : make('err.server.title', 'err.server.body', 'wait');
  }
}
