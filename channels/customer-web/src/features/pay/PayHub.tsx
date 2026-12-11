import { Icon, type IconName } from '../../components/Icon';
import { t, type MessageKey } from '../../i18n';

type RowId = 'transfer' | 'account' | 'payees' | 'paynow' | 'qr' | 'receive' | 'bills';

interface Row {
  id: RowId;
  icon: IconName;
  tile: '' | 'sky' | 'sand';
  title: MessageKey;
  sub: MessageKey;
  live: boolean;
}

const ROWS: Row[] = [
  { id: 'transfer', icon: 'swap', tile: '', title: 'pay.transfer', sub: 'pay.transfer.sub', live: true },
  { id: 'account', icon: 'send', tile: '', title: 'pay.account', sub: 'pay.account.sub', live: true },
  { id: 'paynow', icon: 'plane', tile: 'sky', title: 'pay.paynow', sub: 'pay.paynow.sub', live: true },
  { id: 'qr', icon: 'scan', tile: 'sky', title: 'pay.qr', sub: 'pay.qr.sub', live: true },
  { id: 'payees', icon: 'people', tile: 'sky', title: 'pay.payees', sub: 'pay.payees.sub', live: true },
  { id: 'receive', icon: 'wallet', tile: 'sand', title: 'pay.receive', sub: 'pay.receive.sub', live: true },
  { id: 'bills', icon: 'bill', tile: 'sand', title: 'pay.bills', sub: 'soon.label', live: false },
];

export type HubAction = Exclude<RowId, 'bills'>;

/** A row that is not built yet is plain muted text: no chip, no chevron, nothing to tap. */
export function PayHub({ onAction }: { onAction: (a: HubAction) => void }) {
  return (
    <div className="content">
      <div className="hub">
        {ROWS.map((r) => (
          <button key={r.id} type="button" className="vst" disabled={!r.live} onClick={r.live ? () => onAction(r.id as HubAction) : undefined}>
            <span className={`tile ${r.tile}`.trim()}>
              <Icon name={r.icon} />
            </span>
            <span className="tx">
              <b>{t(r.title)}</b>
              <span>{t(r.sub)}</span>
            </span>
            {r.live ? <Icon name="chev" /> : null}
          </button>
        ))}
      </div>
    </div>
  );
}
