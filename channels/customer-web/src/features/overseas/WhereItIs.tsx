import { Icon } from '../../components/Icon';
import type { WhereItIs as Where } from './logic';

/** Where a payment abroad stands: the tile is green only when the money is there. */
export function WhereItIs({ where }: { where: Where }) {
  return (
    <div className="sthead" role="status">
      <span className={where.arrived ? 'sttile moved' : 'sttile soft'}>
        <Icon name={where.arrived ? 'check' : 'plane'} />
      </span>
      <div>
        <h2>{where.title}</h2>
        <p>{where.line}</p>
      </div>
    </div>
  );
}
