import { useMoneyLockAvailability, useMoneyLocks } from '../../api/moneyLockApi';
import { useHome } from '../../api/queries';
import { t } from '../../i18n';
import { formatMoney } from '../../money';

interface Props {
  /** The BFF's sentence for the refusal, shown as given. */
  message: string | null;
  onChange: () => void;
  onOpenMoneyLock: () => void;
}

/**
 * "Some of your money is locked" (screen 36): a payment the bank refused because part of the money is locked (reason code FUNDS_LOCKED).
 * The figures are the customer's own, as the Money Lock reads give them; nothing is added or subtracted here.
 * Available comes from the availability read of the account, not from the refusal.
 */
export function LockedRefusal({ message, onChange, onOpenMoneyLock }: Props) {
  const lock = useMoneyLocks().data?.[0];
  const home = useHome().data;
  const account = home?.accounts.find((a) => a.accountId === lock?.accountId) ?? home?.accounts[0];
  const availability = useMoneyLockAvailability(account?.accountId).data;
  const available = availability?.availableBalance ?? null;
  const rows: Array<readonly [string, string]> = [];
  if (availability) rows.push([account?.name ?? t('ml.row.balance'), formatMoney(availability.balance)]);
  if (lock) rows.push([t('ml.row.locked'), formatMoney(lock.amount)]);
  if (available) rows.push([t('ml.row.available'), formatMoney(available)]);
  return (
    <>
      <div role="alert">
        <p className="caps" style={{ marginBottom: 6 }}>
          {t('ml.refusal.kicker')}
        </p>
        <h1>{t('ml.refusal.title')}</h1>
        {message ? <p>{message}</p> : null}
      </div>
      {rows.length > 0 ? (
        <dl className="panelcard" style={{ padding: '4px 16px', marginTop: 16 }}>
          {rows.map(([k, v]) => (
            <div className={k === t('ml.row.available') ? 'kv focus' : 'kv'} key={k}>
              <dt>{k}</dt>
              <dd>{v}</dd>
            </div>
          ))}
        </dl>
      ) : null}
      <div className="opts">
        <button type="button" className="btn primary" onClick={onChange}>
          {t('reject.change')}
        </button>
        <button type="button" className="btn quiet" onClick={onOpenMoneyLock}>
          {t('ml.refusal.open')}
        </button>
      </div>
    </>
  );
}
