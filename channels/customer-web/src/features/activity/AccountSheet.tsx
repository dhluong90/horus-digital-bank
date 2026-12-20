import { useEffect, useRef } from 'react';
import type { Account } from '../../api/types';
import { Icon } from '../../components/Icon';
import { formatMoney } from '../../money';
import { t } from '../../i18n';

/** Screen 31: the customer's accounts, one radio row each. Picking one reloads the list for that account (D-118). */
export function AccountSheet({ accounts, selectedId, onPick, onClose }: { accounts: Account[]; selectedId: string; onPick: (id: string) => void; onClose: () => void }) {
  const first = useRef<HTMLButtonElement>(null);
  useEffect(() => {
    first.current?.focus();
    const esc = (e: KeyboardEvent) => e.key === 'Escape' && onClose();
    window.addEventListener('keydown', esc);
    return () => window.removeEventListener('keydown', esc);
  }, [onClose]);
  return (
    <div className="scrimm" onClick={onClose} role="presentation">
      <div className="msheet" role="dialog" aria-modal="true" aria-labelledby="accsheet-h" onClick={(e) => e.stopPropagation()}>
        <span className="grab" aria-hidden="true" />
        <h2 id="accsheet-h">{t('activity.sheet.title')}</h2>
        <p className="sub">{t('activity.sheet.sub')}</p>
        <div role="radiogroup" aria-labelledby="accsheet-h" className="opts-list">
          {accounts.map((a, i) => {
            const on = a.accountId === selectedId;
            return (
              <button key={a.accountId} ref={on ? first : undefined} type="button" role="radio" aria-checked={on} className={on ? 'optrow on' : 'optrow'} onClick={() => onPick(a.accountId)} data-first={i === 0 ? '' : undefined}>
                <span className={on ? 'radio on' : 'radio'}>{on ? <Icon name="check" /> : null}</span>
                <span className="tx">
                  <b>
                    {a.name} ••• {a.maskedNumber}
                  </b>
                  {i === 0 ? <span>{t('activity.account.main')}</span> : null}
                </span>
                <span className="amt">{formatMoney(a.balance)}</span>
              </button>
            );
          })}
        </div>
      </div>
    </div>
  );
}
