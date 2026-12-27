import { Icon, type IconName } from '../../components/Icon';
import type { WhereItIs as Where } from './logic';

/** Green only when the money has moved for good: it is there, or it is back. */
const LOOK: Record<Where['state'], { tile: string; icon: IconName }> = {
  MOVING: { tile: 'sttile soft', icon: 'plane' },
  ARRIVED: { tile: 'sttile moved', icon: 'check' },
  RETURNED: { tile: 'sttile moved', icon: 'check' },
  NOT_SENT: { tile: 'sttile', icon: 'info' },
};

/** Where a payment abroad stands. */
export function WhereItIs({ where }: { where: Where }) {
  const look = LOOK[where.state];
  return (
    <div className="sthead" role="status">
      <span className={look.tile}>
        <Icon name={look.icon} />
      </span>
      <div>
        <h2>{where.title}</h2>
        <p>{where.line}</p>
        {where.note ? (
          <p>
            <strong>{where.note}</strong>
          </p>
        ) : null}
      </div>
    </div>
  );
}
