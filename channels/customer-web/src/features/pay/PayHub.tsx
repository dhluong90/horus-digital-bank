import { Icon, type IconName } from '../../components/Icon';
import { t, type MessageKey } from '../../i18n';

interface Row {
  id: 'transfer' | 'account' | 'payees' | 'paynow' | 'bills';
  icon: IconName;
  tile: '' | 'sky' | 'sand';
  title: MessageKey;
  sub: MessageKey;
  live: boolean;
}

const ROWS: Row[] = [
  { id: 'transfer', icon: 'swap', tile: '', title: 'pay.transfer', sub: 'pay.transfer.sub', live: true },
  { id: 'account', icon: 'send', tile: '', title: 'pay.account', sub: 'pay.account.sub', live: true },
  { id: 'payees', icon: 'people', tile: 'sky', title: 'pay.payees', sub: 'pay.payees.sub', live: true },
  { id: 'paynow', icon: 'plane', tile: 'sky', title: 'pay.paynow', sub: 'pay.paynow.sub', live: false },
  { id: 'bills', icon: 'bill', tile: 'sand', title: 'pay.bills', sub: 'pay.bills.sub', live: false },
];

export function PayHub({ onTransfer, onAccount, onPayees }: { onTransfer: () => void; onAccount: () => void; onPayees: () => void }) {
  const go = { transfer: onTransfer, account: onAccount, payees: onPayees, paynow: onTransfer, bills: onTransfer };
  return (
    <div className="content">
      <div className="hub">
        {ROWS.map((r) => (
          <button key={r.id} type="button" className="vst" disabled={!r.live} onClick={r.live ? go[r.id] : undefined}>
            <span className={`tile ${r.tile}`.trim()}>
              <Icon name={r.icon} />
            </span>
            <span className="tx">
              <b>
                {t(r.title)}
                {r.live ? null : <span className="chip">{t('soon.chip')}</span>}
              </b>
              <span>{t(r.sub)}</span>
            </span>
            {r.live ? <Icon name="chev" /> : null}
          </button>
        ))}
      </div>
    </div>
  );
}
