import { formatInstant } from '../../clock';
import { NoticeView } from '../../components/NoticeView';
import { t } from '../../i18n';
import type { Progress } from './useWhatBecame';

const started = (at: string) => [{ label: t('checking.started'), value: formatInstant(at) }];

/** While the result is not known. The customer can only leave: nothing here starts another payment. */
export function CheckingView({ long, unreached, startedAt, onExit }: Progress & { startedAt: string; onExit: () => void }) {
  return (
    <NoticeView
      title={t('checking.title')}
      body={t(unreached ? (long ? 'checking.unreachedLong' : 'checking.unreached') : long ? 'checking.long' : 'checking.body')}
      detail={t('checking.once')}
      facts={long ? started(startedAt) : undefined}
      tone="wait"
      primary={{ label: t('reject.close'), onClick: onExit }}
    />
  );
}

/** The app stops asking. It must be seen once: otherwise the form would open as if nothing had happened. */
export const GivenUpView = ({ startedAt, onActivity, onExit }: { startedAt: string | undefined; onActivity: () => void; onExit: () => void }) => (
  <NoticeView title={t('checking.gaveUp.title')} body={t('checking.gaveUp.body')} facts={startedAt ? started(startedAt) : undefined} tone="wait" icon="info" primary={{ label: t('checking.gaveUp.activity'), onClick: onActivity }} secondary={{ label: t('reject.close'), onClick: onExit }} />
);
