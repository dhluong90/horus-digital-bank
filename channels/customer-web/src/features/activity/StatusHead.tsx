import type { ActPayment } from '../../api/activityApi';
import { Icon } from '../../components/Icon';
import { isMoved } from './format';

/** What the status tile shows: green once the money has moved for good, grey while waiting or when nothing was sent. */
export function StatusHead({ payment }: { payment: ActPayment }) {
  const moved = isMoved(payment);
  return (
    <div className="sthead" role="status">
      <span className={moved ? 'sttile moved' : 'sttile'}>
        <Icon name={moved ? 'check' : 'clock'} />
      </span>
      <div>
        <h2>{payment.progress.headline}</h2>
        <p>{payment.progress.detail}</p>
      </div>
    </div>
  );
}
