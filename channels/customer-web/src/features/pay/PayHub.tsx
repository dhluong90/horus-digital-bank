import { Icon, type IconName } from '../../components/Icon';
import { t, type MessageKey } from '../../i18n';
import type { PayMethod } from '../../api/methodsApi';

type RowId = 'transfer' | 'account' | 'payees' | 'paynow' | 'qr' | 'receive' | 'bills';

interface Row {
  id: RowId;
  icon: IconName;
  tile: '' | 'sky' | 'sand';
  title: MessageKey;
  sub: MessageKey;
  live: boolean;
}

const ROWS: Record<RowId, Row> = {
  transfer: { id: 'transfer', icon: 'swap', tile: '', title: 'pay.transfer', sub: 'pay.transfer.sub', live: true },
  account: { id: 'account', icon: 'send', tile: '', title: 'pay.account', sub: 'pay.account.sub', live: true },
  paynow: { id: 'paynow', icon: 'plane', tile: 'sky', title: 'pay.paynow', sub: 'pay.paynow.sub', live: true },
  qr: { id: 'qr', icon: 'scan', tile: 'sky', title: 'pay.qr', sub: 'pay.qr.sub', live: true },
  payees: { id: 'payees', icon: 'people', tile: 'sky', title: 'pay.payees', sub: 'pay.payees.sub', live: true },
  receive: { id: 'receive', icon: 'wallet', tile: 'sand', title: 'pay.receive', sub: 'pay.receive.sub', live: true },
  bills: { id: 'bills', icon: 'bill', tile: 'sand', title: 'pay.bills', sub: 'soon.label', live: false },
};

/** Which screen draws each channel type the bank can list. A type with no screen here is not shown. */
const SCREEN_OF_TYPE: Record<string, RowId> = {
  OWN_TRANSFER: 'transfer',
  SG_FAST_ACCOUNT: 'account',
  PAYNOW_PROXY: 'paynow',
  SGQR: 'qr',
};

/** Screens that are not a way to pay: they follow the bank's list. */
const ALWAYS: RowId[] = ['payees', 'receive', 'bills'];

export type HubAction = Exclude<RowId, 'bills'>;

/** The rows to draw: the bank's methods in the bank's order, then the other screens.
 *  `methods` is null while the list is unknown or could not be read; then every method is offered and the payment itself decides. */
export function hubRows(methods: readonly PayMethod[] | null): Row[] {
  const fromBank: Row[] = (methods ?? Object.keys(SCREEN_OF_TYPE).map((type) => ({ type, available: true })))
    .flatMap((m) => {
      const id = SCREEN_OF_TYPE[m.type];
      const row = id ? ROWS[id] : undefined;
      return row ? [m.available ? row : { ...row, live: false, sub: 'pay.unavailable' as MessageKey }] : [];
    });
  return [...fromBank, ...ALWAYS.map((id) => ROWS[id])];
}

/** A row that is not available is plain muted text: no chip, no chevron, nothing to tap. */
export function PayHub({ onAction, methods, loading = false }: { onAction: (a: HubAction) => void; methods: readonly PayMethod[] | null; loading?: boolean }) {
  if (loading) {
    return (
      <div className="content">
        <p className="muted" role="status">{t('pay.loading')}</p>
      </div>
    );
  }
  return (
    <div className="content">
      <div className="hub">
        {hubRows(methods).map((r) => (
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
