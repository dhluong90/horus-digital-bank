import { NoticeView } from '../../components/NoticeView';
import { formatCallBy } from '../../clock';
import { t } from '../../i18n';
import type { CallBackHold } from '../../api/types';

/** The call-back line, in the bank's time zone. It states when we will call and nothing else. */
export function callByLine(hold: CallBackHold): string {
  const { day, text } = formatCallBy(hold.callBackBy);
  return t(`hold.${day}`, { time: text });
}

/**
 * "We will call you before sending this" (screen 25). It gives the time and nothing about why, and makes no claim about the
 * payee or the payment. Done is the only action.
 */
export function HoldView({ hold, onDone }: { hold: CallBackHold; onDone: () => void }) {
  return <NoticeView title={t('hold.title')} body={callByLine(hold)} tone="wait" icon="clock" primary={{ label: t('common.done'), onClick: onDone }} />;
}
