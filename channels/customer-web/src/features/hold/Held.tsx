import { Icon } from '../../components/Icon';
import { MoneyInline } from '../../components/Money';
import { formatInstant } from '../../clock';
import { t } from '../../i18n';
import type { HeldPayment } from '../../api/types';
import { callByLine } from './HoldView';

/** Screen 26: one banner on Home, newest hold first. It opens Activity, where the held payments are listed. */
export function HeldBanner({ held, onOpen }: { held: HeldPayment[]; onOpen: () => void }) {
  const first = held[0];
  if (!first) return null;
  return (
    <button type="button" className="held-banner" onClick={onOpen} aria-label={t('held.banner.open')}>
      <span className="hb-ic">
        <Icon name="clock" />
      </span>
      <span className="hb-tx">
        <b>{first.title || t('held.banner.title')}</b>
        <span>{callByLine(first.hold)}</span>
      </span>
      <Icon name="chev" />
    </button>
  );
}

/** Words the notice with a time of the bank's choosing. The server sends fixed words with a `{holdExpiresAt}` slot. */
export function noticeLine(hold: HeldPayment['hold']): string {
  return t('held.notice', { at: formatInstant(hold.holdExpiresAt) });
}

/** A type this app does not know reads as a plain "Payment" (D-107). */
const titleOf = (type: string) => (type === 'OWN_TRANSFER' ? t('held.row.transfer') : t('held.row.title'));

/** Screen 27: a held payment in Activity. The amount leaves the account, so it reads as a minus, and the status is plain text under it. */
export function HeldRow({ payment, onOpen }: { payment: HeldPayment; onOpen?: () => void }) {
  const out = { currency: payment.amount.currency, amountMinor: -Math.abs(payment.amount.amountMinor) };
  const body = (
    <>
      <span className="ic-arch">
        <Icon name="clock" />
      </span>
      <span className="m">
        <span className="t">{titleOf(payment.type)}</span>
        <span className="s wrap">{noticeLine(payment.hold)}</span>
      </span>
      <span className="v">
        <MoneyInline money={out} />
        <span className="st">{t('held.row.status')}</span>
      </span>
    </>
  );
  return (
    <li className="row held-row">
      {onOpen ? (
        <button type="button" className="rowbtn" onClick={onOpen}>
          {body}
        </button>
      ) : (
        body
      )}
    </li>
  );
}
