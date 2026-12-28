import { StaleNote } from '../../components/StaleNote';
import { Icon } from '../../components/Icon';
import { t } from '../../i18n';
import { formatCallBy } from '../../clock';
import { formatMoney } from '../../money';
import { usePayMethods } from '../../api/methodsApi';
import type { ToConfirm } from '../../api/toConfirm';
import { methodLabel } from '../activity/format';
import { seenPayments } from './seen';

/** "3:40 pm", with the day when it is not today. The time is the bank's; nothing counts down here. */
export function limitText(confirmBy: string): string {
  const { day, text } = formatCallBy(confirmBy);
  return day === 'tomorrow' ? t('waiting.tomorrow', { time: text }) : text;
}

const confirmByLine = (confirmBy: string) => t('waiting.by', { time: limitText(confirmBy) });

/**
 * One banner on Home for the payments that wait for the customer's code: a single one opens itself, several open Activity. When none
 * waits, it tells of the last one that ran out of time, until the customer has opened that one or the bank drops it.
 */
export function WaitingBanner({ payments, onOpen, onOpenAll }: { payments: ToConfirm[]; onOpen: (paymentId: string) => void; onOpenAll: () => void }) {
  const seen = seenPayments();
  const waiting = payments.filter((p) => !p.timedOut);
  const first = waiting[0] ?? payments.find((p) => !seen.has(p.paymentId));
  if (!first) return null;
  const several = waiting.length > 1;
  const amount = formatMoney(first.amount);
  const title = several
    ? t('waiting.count', { n: String(waiting.length) })
    : first.timedOut
      ? t('waiting.over.title', { amount })
      : first.payeeName
        ? t('waiting.titleTo', { amount, name: first.payeeName })
        : t('waiting.title', { amount });
  return (
    <button type="button" className="held-banner" onClick={() => (several ? onOpenAll() : onOpen(first.paymentId))}>
      <span className="hb-ic">
        <Icon name={first.timedOut ? 'clock' : 'lock'} />
      </span>
      <span className="hb-tx">
        <b>{title}</b>
        <span>{first.timedOut ? t('waiting.over') : several ? t('waiting.first', { time: limitText(first.confirmBy) }) : confirmByLine(first.confirmBy)}</span>
      </span>
      <Icon name="chev" />
    </button>
  );
}

/** The same payments in Activity, all of them, each opening its details. */
export function WaitingRows({ payments, onOpen }: { payments: ToConfirm[]; onOpen: (paymentId: string) => void }) {
  const methods = usePayMethods().data?.methods;
  /** The payee, else the bank's own name of a type it added, else the app's words for the type. */
  const what = (p: ToConfirm) => {
    const added = methods?.find((m) => m.type === p.channelType)?.displayName;
    return p.payeeName ? t('waiting.to', { name: p.payeeName }) : methodLabel({ paymentType: p.type, ...(added ? { paymentTypeName: added } : {}) });
  };
  const section = (id: string, title: string, list: ToConfirm[]) =>
    list.length > 0 ? (
      <section aria-labelledby={id}>
        <h2 id={id} className="sec-h">
          {title}
        </h2>
        <ul className="rows">
          {list.map((p) => (
            <li key={p.paymentId} className="row act-li">
              <button type="button" className="rowbtn" onClick={() => onOpen(p.paymentId)}>
                <span className="ic-arch tone-wait">
                  <Icon name={p.timedOut ? 'clock' : 'lock'} />
                </span>
                <span className="m">
                  <span className="t wrap">{t(p.timedOut ? 'waiting.over.title' : 'waiting.title', { amount: formatMoney(p.amount) })}</span>
                  <span className="s wrap">{what(p)}</span>
                  <span className="s wrap">{p.timedOut ? t('waiting.over') : confirmByLine(p.confirmBy)}</span>
                </span>
                <Icon name="chev" />
              </button>
            </li>
          ))}
        </ul>
      </section>
    ) : null;
  return (
    <>
      {section('act-waiting', t('waiting.section'), payments.filter((p) => !p.timedOut))}
      {section('act-over', t('waiting.section.over'), payments.filter((p) => p.timedOut))}
    </>
  );
}

/** The list of payments that wait could not be read again: what is shown may be old, or something may be missing. */
export function WaitingStale({ stale }: { stale: boolean }) {
  return <StaleNote of={[{ isError: stale, data: null }]} text={t('waiting.stale')} />;
}
