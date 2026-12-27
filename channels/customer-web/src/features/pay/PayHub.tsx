import { Fragment } from 'react';
import { JourneyView } from '../../components/Chrome';
import { Icon, type IconName } from '../../components/Icon';
import { t, type MessageKey } from '../../i18n';
import type { PayMethod } from '../../api/methodsApi';

type RowId = 'transfer' | 'account' | 'payees' | 'paynow' | 'qr' | 'receive' | 'bills' | 'upcoming' | 'giro' | 'overseas';

interface Row {
  id: RowId;
  icon: IconName;
  title: MessageKey;
  sub: MessageKey;
  live: boolean;
  /** A row that starts a group draws the group's heading above it. */
  heading?: MessageKey;
}

const ROWS: Record<RowId, Row> = {
  transfer: { id: 'transfer', icon: 'swap', title: 'pay.transfer', sub: 'pay.transfer.sub', live: true },
  account: { id: 'account', icon: 'send', title: 'pay.account', sub: 'pay.account.sub', live: true },
  paynow: { id: 'paynow', icon: 'plane', title: 'pay.paynow', sub: 'pay.paynow.sub', live: true },
  qr: { id: 'qr', icon: 'scan', title: 'pay.qr', sub: 'pay.qr.sub', live: true },
  payees: { id: 'payees', icon: 'people', title: 'pay.payees', sub: 'pay.payees.sub', live: true },
  receive: { id: 'receive', icon: 'wallet', title: 'pay.receive', sub: 'pay.receive.sub', live: true },
  bills: { id: 'bills', icon: 'bill', title: 'pay.bills', sub: 'pay.bills.sub2', live: true },
  upcoming: { id: 'upcoming', icon: 'clock', title: 'pay.upcoming', sub: 'pay.upcoming.sub', live: true, heading: 'pay.manage' },
  overseas: { id: 'overseas', icon: 'plane', title: 'pay.overseas', sub: 'pay.overseas.sub', live: true },
  giro: { id: 'giro', icon: 'wallet', title: 'pay.giro', sub: 'pay.giro.sub', live: true },
};

/** Which screen draws each channel type the bank can list. A type with no screen here is not shown. */
const SCREEN_OF_TYPE: Record<string, RowId> = {
  OWN_TRANSFER: 'transfer',
  SG_FAST_ACCOUNT: 'account',
  PAYNOW_PROXY: 'paynow',
  SGQR: 'qr',
  SG_SWIFT_OUT: 'overseas',
  SG_XB_PAYNOW: 'overseas',
};

/** Screens that are not a way to pay: they follow the bank's list. */
const ALWAYS: RowId[] = ['payees', 'receive', 'bills', 'upcoming'];

export type HubAction = RowId;

/** The rows to draw: the bank's methods in the bank's order, then the other screens.
 *  `methods` is null while the list is unknown or could not be read; then every method is offered and the payment itself decides. */
export function hubRows(methods: readonly PayMethod[] | null, options: { giro?: boolean } = {}): Row[] {
  const fromBank: Row[] = (methods ?? Object.keys(SCREEN_OF_TYPE).map((type) => ({ type, available: true })))
    .flatMap((m) => {
      const id = SCREEN_OF_TYPE[m.type];
      const row = id ? ROWS[id] : undefined;
      return row ? [m.available ? row : { ...row, live: false, sub: 'pay.unavailable' as MessageKey }] : [];
    });
  // Direct debits are offered only when the feature is switched on (it follows a contract still in review).
  // Two payment types draw one screen: the row appears once, at the first of them, and can be used when either type can.
  const once = fromBank
    .filter((r, i) => fromBank.findIndex((x) => x.id === r.id) === i)
    .map((r) => fromBank.find((x) => x.id === r.id && x.live) ?? r);
  return [...once, ...ALWAYS.map((id) => ROWS[id]), ...(options.giro ? [ROWS.giro] : [])];
}

/** A row that is not available is plain muted text: no tag, no chevron, nothing to tap. */
export function PayHub({ onAction, methods, loading = false, giro = false, giroWaiting = 0 }: { onAction: (a: HubAction) => void; methods: readonly PayMethod[] | null; loading?: boolean; giro?: boolean; giroWaiting?: number }) {
  if (loading) {
    return (
      <JourneyView title={t('pay.title')} root>
        <div role="status" className="prows">
          <span className="sr-only">{t('pay.loading')}</span>
          {[0, 1, 2].map((i) => (
            <div className="prow skel" aria-hidden="true" key={i}>
              <span className="ic-arch" />
              <span className="tx">
                <span className="bar" />
                <span className="bar short" />
              </span>
            </div>
          ))}
        </div>
      </JourneyView>
    );
  }
  return (
    <JourneyView title={t('pay.title')} root>
      <div className="prows">
        {hubRows(methods, { giro }).map((r) => (
          <Fragment key={r.id}>
            {r.heading ? <h2 className="sec-h">{t(r.heading)}</h2> : null}
            <button type="button" className="prow" disabled={!r.live} onClick={r.live ? () => onAction(r.id) : undefined}>
              <span className="ic-arch">
                <Icon name={r.icon} />
              </span>
              <span className="tx">
                <b>{t(r.title)}</b>
                <span>{r.id === 'giro' && giroWaiting > 0 ? t('pay.giro.waiting', { count: String(giroWaiting) }) : t(r.sub)}</span>
              </span>
              {r.live ? <Icon name="chev" /> : null}
            </button>
          </Fragment>
        ))}
      </div>
    </JourneyView>
  );
}
