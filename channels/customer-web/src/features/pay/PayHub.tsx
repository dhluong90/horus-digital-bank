import { Fragment, useLayoutEffect, useRef } from 'react';
import { JourneyView } from '../../components/Chrome';
import { Icon, type IconName } from '../../components/Icon';
import { t, type MessageKey } from '../../i18n';
import type { PayMethod } from '../../api/methodsApi';
import { PROXY_METHODS, type ConfiguredType, type ProxyMethod } from '../../api/proxyApi';

type RowId = 'transfer' | 'account' | 'payees' | 'paynow' | 'qr' | 'receive' | 'bills' | 'upcoming' | 'giro' | 'overseas';

interface Row {
  id: RowId;
  /** Unique on the page: the row id, or the payment type for a type the bank added. */
  key: string;
  icon: IconName;
  title: MessageKey;
  /** The type the bank added by configuration that the row pays with; its name is shown instead of `title`. */
  added?: ConfiguredType;
  sub: MessageKey;
  live: boolean;
  /** A row that starts a group draws the group's heading above it. */
  heading?: MessageKey;
}

const ROWS: Record<RowId, Row> = {
  transfer: { id: 'transfer', key: 'transfer', icon: 'swap', title: 'pay.transfer', sub: 'pay.transfer.sub', live: true },
  account: { id: 'account', key: 'account', icon: 'send', title: 'pay.account', sub: 'pay.account.sub', live: true },
  paynow: { id: 'paynow', key: 'paynow', icon: 'plane', title: 'pay.paynow', sub: 'pay.paynow.sub', live: true },
  qr: { id: 'qr', key: 'qr', icon: 'scan', title: 'pay.qr', sub: 'pay.qr.sub', live: true },
  payees: { id: 'payees', key: 'payees', icon: 'people', title: 'pay.payees', sub: 'pay.payees.sub', live: true },
  receive: { id: 'receive', key: 'receive', icon: 'wallet', title: 'pay.receive', sub: 'pay.receive.sub', live: true },
  bills: { id: 'bills', key: 'bills', icon: 'bill', title: 'pay.bills', sub: 'pay.bills.sub2', live: true },
  upcoming: { id: 'upcoming', key: 'upcoming', icon: 'clock', title: 'pay.upcoming', sub: 'pay.upcoming.sub', live: true, heading: 'pay.manage' },
  overseas: { id: 'overseas', key: 'overseas', icon: 'plane', title: 'pay.overseas', sub: 'pay.overseas.sub', live: true },
  giro: { id: 'giro', key: 'giro', icon: 'wallet', title: 'pay.giro', sub: 'pay.giro.sub', live: true },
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

/** The screen of each way to pay a type added by configuration can follow (`paidLike`). A type with another value is not shown. */
const SCREEN_OF_PAID_LIKE: Record<string, RowId> = { PAYNOW_PROXY: 'paynow' };

/** Screens that are not a way to pay: they follow the bank's list. */
const ALWAYS: RowId[] = ['payees', 'receive', 'bills', 'upcoming'];

/** A screen to open, or a type the bank added: its screen opens under the bank's name and pays with that type. */
export type HubAction = RowId | ConfiguredType;

/** What the row pays to: every kind, the one kind it takes, or a PayNow ID in general. */
function paysTo(kinds: readonly ProxyMethod[]): MessageKey {
  if (kinds.length === PROXY_METHODS.length) return 'pay.paynow.sub';
  return kinds.length === 1 ? `pay.paynow.sub.${kinds[0]!}` : 'pay.paynow.sub.some';
}

/** The type a method pays with when the bank added it and this app has a screen for it. */
export const addedTypeOf = (m: PayMethod | undefined): ConfiguredType | null => (m ? (rowOf(m)?.added ?? null) : null);

function rowOf(m: PayMethod): Row | undefined {
  const known = SCREEN_OF_TYPE[m.type];
  if (known) return ROWS[known];
  const like = m.paidLike ? SCREEN_OF_PAID_LIKE[m.paidLike] : undefined;
  // Only the kinds the bank gives the type and this app knows. With none, or no list from an older server, there is no row.
  const kinds = PROXY_METHODS.filter((k) => m.proxyMethods?.includes(k));
  if (!like || !m.displayName || kinds.length === 0) return undefined;
  return { ...ROWS[like], key: m.type, sub: paysTo(kinds), added: { type: m.type, name: m.displayName, proxyMethods: kinds } };
}

/** The rows to draw: the bank's methods in the bank's order, then the other screens, then direct debits when the bank offers them.
 *  `methods` is null while the list is unknown or could not be read; then every built-in method is offered and the payment itself decides. */
export function hubRows(methods: readonly PayMethod[] | null, options: { directDebits?: boolean } = {}): Row[] {
  const fromBank: Row[] = (methods ?? Object.keys(SCREEN_OF_TYPE).map((type) => ({ type, available: true }))).flatMap((m) => {
    const row = rowOf(m);
    return row ? [m.available ? row : { ...row, live: false, sub: 'pay.unavailable' as MessageKey }] : [];
  });
  // Two payment types draw one screen: the row appears once, at the first of them, and can be used when either type can.
  const once = fromBank
    .filter((r, i) => fromBank.findIndex((x) => x.key === r.key) === i)
    .map((r) => fromBank.find((x) => x.key === r.key && x.live) ?? r);
  return [...once, ...ALWAYS.map((id) => ROWS[id]), ...(options.directDebits ? [ROWS.giro] : [])];
}

/** The bank's list could not be read; `reading` while the next try runs. */
interface Unread {
  reading: boolean;
  again: () => void;
}

/** Says that some ways to pay may be missing. The button is only marked as disabled while a try runs, so it keeps the keyboard focus. */
function UnreadNote({ reading, again }: Unread) {
  const button = useRef<HTMLButtonElement>(null);
  useLayoutEffect(() => {
    const el = button.current;
    // The list has arrived and this note goes away: a customer whose focus was on the button continues at the page title.
    return () => {
      if (!el || document.activeElement !== el) return;
      const title = el.closest('.view')?.querySelector('h1');
      title?.setAttribute('tabindex', '-1');
      title?.focus();
    };
  }, []);
  return (
    <div className="unread">
      <p className="banner calm" role="status">
        <Icon name="info" />
        <span>{t('pay.unread')}</span>
      </p>
      <button ref={button} type="button" className="btn outline small" aria-disabled={reading} onClick={reading ? undefined : again}>
        {t(reading ? 'pay.unread.reading' : 'common.retry')}
      </button>
    </div>
  );
}

/** A row that is not available is plain muted text: no tag, no chevron, nothing to tap. */
export function PayHub({ onAction, methods, loading = false, directDebits = false, giroWaiting = 0, unread, checking = false }: { onAction: (a: HubAction) => void; methods: readonly PayMethod[] | null; loading?: boolean; directDebits?: boolean; giroWaiting?: number; unread?: Unread | undefined; /** A payment abroad whose result is not known yet: its row says so and always opens. */ checking?: boolean }) {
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
      {unread ? <UnreadNote {...unread} /> : null}
      <div className="prows">
        {hubRows(methods, { directDebits }).map((row) => (checking && row.id === 'overseas' ? { ...row, live: true, sub: 'checking.title' as const } : row)).map((r) => (
          <Fragment key={r.key}>
            {r.heading ? <h2 className="sec-h">{t(r.heading)}</h2> : null}
            <button type="button" className="prow" disabled={!r.live} onClick={r.live ? () => onAction(r.added ?? r.id) : undefined}>
              <span className="ic-arch">
                <Icon name={r.icon} />
              </span>
              <span className="tx">
                <b>{r.added?.name ?? t(r.title)}</b>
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
