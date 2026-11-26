import { ErrorBanner } from '../../components/Chrome';
import { Icon, type IconName } from '../../components/Icon';
import { MoneyDisplay } from '../../components/Money';
import { greetingKey, t, type MessageKey } from '../../i18n';
import { formatMoney } from '../../money';
import type { Home as HomeData } from '../../api/types';
import type { ApiError } from '../../api/client';

export type QuickAction = 'paynow' | 'transfer' | 'bills' | 'payees';
const ACTIONS: ReadonlyArray<{ id: QuickAction; icon: IconName }> = [
  { id: 'paynow', icon: 'plane' },
  { id: 'transfer', icon: 'swap' },
  { id: 'bills', icon: 'bill' },
  { id: 'payees', icon: 'people' },
];

function initials(name: string): string {
  return name.split(/\s+/).filter(Boolean).slice(0, 2).map((w) => w.charAt(0).toUpperCase()).join('');
}

interface Props {
  home: HomeData | undefined;
  error: ApiError | null;
  onAction: (a: QuickAction) => void;
  onProfile: () => void;
}

export function HomeScreen({ home, error, onAction, onProfile }: Props) {
  const primary = home?.accounts[0];
  const others = home?.accounts.slice(1) ?? [];
  return (
    <>
      <div className="topbar">
        <div className="greet">
          <small>{t(greetingKey(new Date().getHours()))}</small>
          <b>{home?.displayName ?? ' '}</b>
        </div>
        <button type="button" className="avatar" onClick={onProfile} aria-label={t('profile.open')}>
          {home ? initials(home.displayName) : ''}
        </button>
      </div>
      <div className="content">
        {error ? <ErrorBanner>{t('home.error')}</ErrorBanner> : null}
        {!home && !error ? <div className="skeleton" style={{ height: 180 }} role="status" aria-label={t('common.loading')} /> : null}
        {home && !primary ? <p className="emptyst">{t('home.noAccounts')}</p> : null}
        {primary ? (
          <section className="bal" aria-label={t('home.accounts')}>
            <div className="art" aria-hidden="true">
              <i />
              <i />
              <i />
            </div>
            <div className="lbl">
              {primary.name} ••• {primary.maskedNumber}
            </div>
            <div className="hero disp">
              <MoneyDisplay money={primary.balance} />
            </div>
            {others.length > 0 ? (
              <ul aria-label={t('home.accounts')}>
                {others.map((a) => (
                  <li key={a.accountId} className="sav">
                    <span>
                      {a.name} ••• {a.maskedNumber}
                    </span>
                    <b>{formatMoney(a.balance)}</b>
                  </li>
                ))}
              </ul>
            ) : null}
          </section>
        ) : null}
        <div className="qas">
          {ACTIONS.map(({ id, icon }) => (
            <button key={id} type="button" className="qa" onClick={() => onAction(id)}>
              <span className="c">
                <Icon name={icon} />
              </span>
              {t(`home.qa.${id}` as MessageKey)}
            </button>
          ))}
        </div>
        <div className="tip" role="note">
          <span className="tile">
            <Icon name="shield" />
          </span>
          <span className="who">
            {t('home.pending.title')}
            <small>{t('home.pending.sub')}</small>
          </span>
        </div>
      </div>
    </>
  );
}
