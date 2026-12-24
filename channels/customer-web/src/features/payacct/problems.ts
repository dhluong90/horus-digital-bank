import { ApiError } from '../../api/client';
import { t, type MessageKey } from '../../i18n';

/** What to tell the customer. `wait` is grey (not their mistake), `error` is red (something must change). */
export interface Notice {
  title: string;
  body: string;
  tone: 'wait' | 'error';
  retryAfterSeconds: number | null;
}

export function retryAfterOf(e: unknown): number | null {
  const v = e instanceof ApiError ? e.problem.retryAfterSeconds : undefined;
  return typeof v === 'number' && v > 0 ? v : null;
}

/** The bank stopped the call because there were too many in a short time: the edge limiter or one of the services. The call did nothing. */
export const isTooMany = (e: unknown): boolean => e instanceof ApiError && e.problem.status === 429;

function tooManyBody(seconds: number | null): string {
  if (seconds === null) return t('err.tooMany.body');
  if (seconds === 1) return t('err.tooMany.second');
  return seconds <= 90 ? t('err.tooMany.seconds', { seconds: String(seconds) }) : t('err.tooMany.minutes', { minutes: String(Math.ceil(seconds / 60)) });
}

/** One line for screens that show a failure as a sentence: too many tries and when to try again, or null for any other failure. */
export function tooManyLine(e: unknown): string | null {
  if (!isTooMany(e)) return null;
  const n = noticeFor(e);
  return `${n.title}. ${n.body}`;
}

/** Maps an API or network failure to the plain wording of the design. Codes never reach the screen. */
export function noticeFor(e: unknown): Notice {
  const retry = retryAfterOf(e);
  const make = (title: MessageKey, body: MessageKey, tone: Notice['tone']): Notice => ({ title: t(title), body: t(body), tone, retryAfterSeconds: retry });
  if (!(e instanceof ApiError)) return make('err.offline.title', 'err.offline.body', 'wait');
  if (isTooMany(e)) return { title: t('err.tooMany.title'), body: tooManyBody(retry), tone: 'wait', retryAfterSeconds: retry };
  const status = e.problem.status;
  switch (e.code) {
    case 'NAME_CHECK_TIMEOUT':
    case 'NAME_CHECK_UNAVAILABLE':
      return make('err.nameFailed.title', 'err.nameFailed.body', 'wait');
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
      return status === 503 ? make('err.unavailable.title', 'err.unavailable.body', 'wait') : make('err.server.title', 'err.server.body', 'wait');
  }
}
