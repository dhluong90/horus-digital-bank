import { t } from '../../i18n';
import { HeldRow } from '../hold/Held';
import type { HeldPayment } from '../../api/types';

/** Activity today lists the payments held for a call-back (screen 27); the full history arrives with its own slice. */
export function Activity({ held, loading }: { held: HeldPayment[]; loading: boolean }) {
  return (
    <div className="content">
      <p className="act-sub">{t('activity.sub')}</p>
      {held.length > 0 ? (
        <ul className="rows" aria-label={t('activity.title')}>
          {held.map((h) => (
            <HeldRow key={h.paymentId} payment={h} />
          ))}
        </ul>
      ) : loading ? null : (
        <p className="emptyst">{t('held.none')}</p>
      )}
    </div>
  );
}
