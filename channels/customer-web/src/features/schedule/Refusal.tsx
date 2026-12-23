import { NoticeView } from '../../components/NoticeView';
import { t, type MessageKey } from '../../i18n';
import { REJECTIONS } from '../payacct/PayAccount';

/** A payment that ended REJECTED, in the neutral words of the bank: nothing moved, then one next step. Codes never show. */
export function Refusal({ code, onAgain, onExit }: { code: string | null; onAgain: () => void; onExit: () => void }) {
  const known = code && REJECTIONS.includes(code) ? code : null;
  return (
    <NoticeView
      title={known ? t(`reject.${known}.title` as MessageKey) : t('reject.default.title')}
      body={known ? t(`reject.${known}.body` as MessageKey) : t('reject.default.body')}
      tone="wait"
      primary={{ label: t('reject.again'), onClick: onAgain }}
      secondary={{ label: t('reject.close'), onClick: onExit }}
    />
  );
}
