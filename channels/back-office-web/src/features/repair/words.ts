import { t } from '../../i18n';
import { word } from '../../labels';
import { formatClock, formatWhen } from '../../time';

/** "today, 9:21 pm" or "15 Dec, 9:21 pm": a time that reads inside a sentence. */
function inSentence(iso: string): string {
  return formatWhen(iso).replace(/^(Today|Yesterday)/, (d) => d.toLowerCase());
}

/**
 * One sentence for a stored hub answer, never a status code: "The hub has no record of this payment, checked today, 9:21 pm."
 * `checkedAt` is left out where the time already sits beside the line.
 */
export function hubSentence(h: { hubStatus: string; hubReference?: string | undefined }, checkedAt?: string): string {
  const time = checkedAt ? inSentence(checkedAt) : undefined;
  if (h.hubStatus === 'NOT_FOUND') return time ? t('repair.hubNoRecordAt', { time }) : t('repair.hubNoRecord');
  const said = word('hub.status', h.hubStatus);
  const status = said.charAt(0).toLowerCase() + said.slice(1);
  if (h.hubReference) return time ? t('repair.hubSaysRefAt', { status, ref: h.hubReference, time }) : t('repair.hubSaysRef', { status, ref: h.hubReference });
  return time ? t('repair.hubSaysAt', { status, time }) : t('repair.hubSays', { status });
}

/** The first word and the rest: "RELEASE NOT_RECEIVED_BY_HUB" -> ["RELEASE", "NOT_RECEIVED_BY_HUB"]. */
function split(detail: string, sep: string): [string, string | undefined] {
  const at = detail.indexOf(sep);
  return at < 0 ? [detail, undefined] : [detail.slice(0, at), detail.slice(at + sep.length).trim() || undefined];
}

/**
 * The audit row's detail in words. The server writes it for its own log ("lease until <instant>", "hub says NOT_FOUND"),
 * so each known action is read from its parts; free text a person wrote (a note, a reason to send back) is kept as written.
 * An action this screen does not know shows no detail rather than a code.
 */
export function auditDetail(action: string, detail: string | undefined): string | undefined {
  if (!detail) return undefined;
  switch (action) {
    case 'OPENED': {
      const [kind, reason] = split(detail, ':');
      return reason ? word('repair.reason', reason) : word('repair.kind', kind);
    }
    case 'CLAIMED': {
      const until = /^lease until (\S+)$/.exec(detail)?.[1];
      return until && !Number.isNaN(Date.parse(until)) ? t('repair.tl.heldUntil', { time: formatClock(until) }) : undefined;
    }
    case 'HUB_CHECKED': {
      const m = /^hub says (\S+)(?: (\S+))?$/.exec(detail);
      return m?.[1] ? hubSentence({ hubStatus: m[1], hubReference: m[2] }) : undefined;
    }
    case 'HUB_RECHECKED': {
      const status = /hub says (\S+)$/.exec(detail)?.[1];
      return status ? t('repair.tl.recheck', { answer: hubSentence({ hubStatus: status }) }) : undefined;
    }
    case 'PREPARED': {
      const [act, reason] = split(detail, ' ');
      return [word('repair.action', act), reason ? word('repair.failedReason', reason) : undefined].filter(Boolean).join('. ');
    }
    case 'APPROVED': {
      const [act, note] = split(detail, ':');
      return [word('repair.action', act), note].filter(Boolean).join('. ');
    }
    case 'REJECTED':
      return detail;
    case 'SUPERSEDED':
      return t('repair.tl.superseded');
    case 'LEASE_CLEARED_BY_CHECKER':
      return t('repair.tl.leaseRanOut');
    default:
      return undefined;
  }
}
