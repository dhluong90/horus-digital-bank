import { useEffect } from 'react';
import { t } from '../i18n';
import { exponentOf, formatMoney, pressKey } from '../money';
import { Icon } from './Icon';

const KEYS = ['1', '2', '3', '4', '5', '6', '7', '8', '9', '.', '0', 'back'] as const;

/** Thousand separators on the typed text, by string operations only. */
export function groupTyped(text: string): string {
  const [whole = '', frac] = text.split('.');
  const grouped = whole.replace(/\B(?=(\d{3})+(?!\d))/g, ',');
  return frac === undefined ? grouped : `${grouped}.${frac}`;
}

/** Zeros that complete the cents while typing ("1,250.5" reads "1,250.50"); shown muted, never part of the typed text. */
export function decimalPadding(text: string, currency: string): string {
  const frac = text.split('.')[1];
  return frac === undefined ? '' : '0'.repeat(Math.max(0, exponentOf(currency) - frac.length));
}

/** The typed amount and the keypad. The text is digits only; the parent turns it into minor units. */
export function AmountPad({ text, currency, onChange }: { text: string; currency: string; onChange: (next: string) => void }) {
  const decimals = exponentOf(currency) > 0;
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (/^\d$/.test(e.key) || e.key === '.') onChange(pressKey(text, e.key, currency));
      else if (e.key === 'Backspace') onChange(pressKey(text, 'back', currency));
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [text, currency, onChange]);
  const symbol = formatMoney({ currency, amountMinor: 0 }).replace(/[\d.,]/g, '');
  return (
    <>
      <div className="amount disp" role="status" aria-label={`${t('transfer.amount')} ${text || '0'}`}>
        <small>{symbol}</small>
        {text ? (
          <span>
            {groupTyped(text)}
            <span className="padzero">{decimalPadding(text, currency)}</span>
          </span>
        ) : (
          <span className="zero">0</span>
        )}
        <span className="caret" aria-hidden="true" />
      </div>
      <div className="keypad" role="group" aria-label={t('transfer.amount')}>
        {KEYS.map((k) => (
          <button
            key={k}
            type="button"
            className="key"
            disabled={k === '.' && !decimals}
            aria-label={k === 'back' ? t('common.back') : k === '.' ? t('keypad.point') : k}
            onClick={() => onChange(pressKey(text, k, currency))}
          >
            {k === 'back' ? <Icon name="del" /> : k}
          </button>
        ))}
      </div>
    </>
  );
}
