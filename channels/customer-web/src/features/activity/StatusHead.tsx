import type { ActPayment } from '../../api/activityApi';
import { Icon } from '../../components/Icon';
import { t } from '../../i18n';
import { isMoved, isNotSent } from './format';

/** What the status tile shows: green once the money has moved for good, grey while waiting or when nothing was sent. */
export function StatusHead({ payment }: { payment: ActPayment }) {
  const moved = isMoved(payment);
  const { headline, detail } = payment.progress;
  // Whatever ended it, a payment that was not sent has the one title; the bank's words say the rest.
  const over = payment.status === 'EXPIRED';
  return (
    <div className="sthead" role="status">
      <span className={moved ? 'sttile moved' : 'sttile'}>
        <Icon name={moved ? 'check' : isNotSent(payment.status) ? 'info' : 'clock'} />
      </span>
      <div>
        <h2>{over ? t('os.rejected.title') : headline}</h2>
        <p>{over ? `${headline}. ${detail}` : detail}</p>
      </div>
    </div>
  );
}
