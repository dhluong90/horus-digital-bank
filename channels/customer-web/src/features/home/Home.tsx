import { StaleNote } from '../../components/StaleNote';
import { ErrorBanner } from '../../components/Chrome';
import { HarbourScene } from '../../components/Harbour';
import { Icon, type IconName } from '../../components/Icon';
import { MoneyDisplay } from '../../components/Money';
import { greetingKey, t, type MessageKey } from '../../i18n';
import { formatMoney } from '../../money';
import { BANK_TIME_ZONE, now, wallClock } from '../../clock';
import type { Home as HomeData, HeldPayment } from '../../api/types';
import type { ToConfirm } from '../../api/toConfirm';
import { WaitingBanner, WaitingStale } from '../confirm/Waiting';
import { HeldBanner } from '../hold/Held';
import type { ApiError } from '../../api/client';

export type QuickAction = 'paynow' | 'transfer' | 'bills' | 'payees';
/** The one action that works end to end today carries the accent. */
const ACTIONS: ReadonlyArray<{ id: QuickAction; icon: IconName; primary?: true }> = [
  { id: 'paynow', icon: 'plane' },
  { id: 'transfer', icon: 'swap', primary: true },
  { id: 'bills', icon: 'bill' },
  { id: 'payees', icon: 'people' },
];

function initials(name: string): string {
  return name.split(/\s+/).filter(Boolean).slice(0, 2).map((w) => w.charAt(0).toUpperCase()).join('');
}

const dateLine = (d: Date) => new Intl.DateTimeFormat('en-SG', { timeZone: BANK_TIME_ZONE, weekday: 'long', day: 'numeric', month: 'long' }).format(d);

interface Props {
  home: HomeData | undefined;
  error: ApiError | null;
  onAction: (a: QuickAction) => void;
  onProfile: () => void;
  onAlerts?: () => void;
  held?: HeldPayment[];
  toConfirm?: ToConfirm[];
  waitingStale?: boolean;
  onOpenPayment?: (paymentId: string) => void;
  onOpenHeld?: () => void;
}

export function HomeScreen({ home, error, onAction, onProfile, onAlerts, held = [], toConfirm = [], waitingStale = false, onOpenPayment, onOpenHeld }: Props) {
  const today = now();
  const greeting = t(greetingKey(wallClock(today).hour));
  const primary = home?.accounts[0];
  return (
    <div className="home">
      <div className="hero">
        <HarbourScene className="scene" viewBox="0 0 390 360" />
        <header className="top">
          <div>
            <h1 className="g">{home ? t('home.greeting', { greeting, name: home.displayName }) : greeting}</h1>
            <p className="d">{dateLine(today)}</p>
          </div>
          <span className="topbtns">
          {onAlerts ? (
            <button type="button" className="avatar bell" onClick={onAlerts} aria-label={t('alerts.open')}>
              <Icon name="bell" />
            </button>
          ) : null}
          <button type="button" className="avatar" onClick={onProfile} aria-label={t('profile.open')}>
            {home ? initials(home.displayName) : ''}
          </button>
          </span>
        </header>
        <section className="hbal" aria-label={t('home.balance')}>
          {primary ? (
            <>
              <p className="l">
                {primary.name} ••• {primary.maskedNumber}
              </p>
              <MoneyDisplay money={primary.balance} className="a disp" />
            </>
          ) : null}
          {!home && !error ? <div className="hbal-wait" role="status" aria-label={t('common.loading')} /> : null}
        </section>
      </div>
      <div className="sheet">
        {error && !home ? <ErrorBanner>{t('home.error')}</ErrorBanner> : null}
        <StaleNote of={[{ isError: error !== null && error !== undefined, data: home }]} />
        <div className="acts">
          {ACTIONS.map(({ id, icon, primary: pri }) => (
            <button key={id} type="button" className={pri ? 'act pri' : 'act'} onClick={() => onAction(id)}>
              <span className="arch">
                <Icon name={icon} />
              </span>
              {t(`home.qa.${id}` as MessageKey)}
            </button>
          ))}
        </div>
        <WaitingStale stale={waitingStale && !error} />
        {onOpenHeld && onOpenPayment ? <WaitingBanner payments={toConfirm} onOpen={onOpenPayment} onOpenAll={onOpenHeld} /> : null}
        {onOpenHeld ? <HeldBanner held={held} onOpen={onOpenHeld} /> : null}
        {home ? <AccountList home={home} /> : null}
      </div>
    </div>
  );
}

function AccountList({ home }: { home: HomeData }) {
  if (home.accounts.length === 0) return <p className="emptyst">{t('home.noAccounts')}</p>;
  return (
    <section aria-labelledby="accounts-h">
      <h2 id="accounts-h" className="sec-h">
        {t('home.accounts')}
      </h2>
      <ul className="rows" aria-label={t('home.accounts')}>
        {home.accounts.map((a) => (
          <li key={a.accountId} className="row">
            <span className="ic-arch">
              <Icon name="wallet" />
            </span>
            <span className="m">
              <span className="t">{a.name}</span>
              <span className="s">••• {a.maskedNumber}</span>
            </span>
            <span className="v">{formatMoney(a.balance)}</span>
          </li>
        ))}
      </ul>
    </section>
  );
}
