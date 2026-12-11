import type { Account } from '../api/types';
import { t } from '../i18n';
import { formatMoney } from '../money';
import { AppBar } from './Chrome';
import { Icon } from './Icon';

/** The "From" row of a review. It is a button with a chevron only when there is another account to choose. */
export function SourceRow({ account, many, onPick }: { account: Account; many: boolean; onPick: () => void }) {
  const label = `${account.name} ••• ${account.maskedNumber}`;
  return (
    <div className="kv">
      <dt>{t('acct.rowFrom')}</dt>
      <dd>
        {many ? (
          <button type="button" className="srcbtn" onClick={onPick} aria-label={`${t('src.title')}: ${label}`}>
            {label}
            <Icon name="chev" />
          </button>
        ) : (
          label
        )}
      </dd>
    </div>
  );
}

/** Choose the account the money leaves from. */
export function SourcePicker(props: { accounts: ReadonlyArray<Account>; selected: string; onChoose: (a: Account) => void; onBack: () => void }) {
  return (
    <div className="view">
      <AppBar title={t('src.title')} onBack={props.onBack} />
      <div className="content listpad">
        <ul className="panelcard" aria-label={t('src.title')}>
          {props.accounts.map((a) => {
            const on = a.accountId === props.selected;
            return (
              <li key={a.accountId}>
                <button type="button" className="lrow" aria-pressed={on} onClick={() => props.onChoose(a)}>
                  <span className="tx">
                    <b>
                      {a.name} ••• {a.maskedNumber}
                    </b>
                    <span>{t('src.available', { amount: formatMoney(a.availableBalance) })}</span>
                  </span>
                  <span className={on ? 'radio on' : 'radio'}>{on ? <Icon name="check" /> : null}</span>
                </button>
              </li>
            );
          })}
        </ul>
      </div>
    </div>
  );
}
