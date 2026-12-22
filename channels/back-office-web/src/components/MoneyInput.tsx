import { exponentOf, parseAmountInput } from '../money';

/** Groups the whole part with commas as the person types: "1234567.5" shows as "1,234,567.5". Text only, no floating point. */
export function groupAmountText(raw: string): string {
  const [whole = '', frac] = raw.split('.');
  const grouped = whole.replace(/\B(?=(\d{3})+(?!\d))/g, ',');
  return frac === undefined ? grouped : `${grouped}.${frac}`;
}

/** Keeps digits and one point, at most `exp` decimals. */
export function cleanAmountText(text: string, currency: string): string {
  const exp = exponentOf(currency);
  const stripped = text.replace(/[^\d.]/g, '');
  const [whole = '', ...rest] = stripped.split('.');
  if (rest.length === 0 || exp === 0) return whole.replace(/^0+(?=\d)/, '');
  return `${whole.replace(/^0+(?=\d)/, '') || '0'}.${rest.join('').slice(0, exp)}`;
}

/** Whole minor units once the person leaves the field: "1234567.5" becomes "1234567.50". Text only, no floating point. */
export function padAmountText(text: string, currency: string): string {
  const exp = exponentOf(currency);
  if (text === '' || exp === 0) return text;
  const [whole = '0', frac = ''] = text.split('.');
  return `${whole || '0'}.${frac.padEnd(exp, '0')}`;
}

export interface MoneyInputProps {
  id: string;
  label: string;
  currency: string;
  /** The clean text (no commas). */
  value: string;
  onChange: (value: string) => void;
}

export function MoneyInput({ id, label, currency, value, onChange }: MoneyInputProps) {
  const invalid = value !== '' && parseAmountInput(value, currency) === null;
  return (
    <div className="field">
      <label htmlFor={id}>{label}</label>
      <div style={{ position: 'relative' }}>
        <input
          id={id}
          className="input num"
          inputMode="decimal"
          autoComplete="off"
          style={{ paddingLeft: 52, textAlign: 'right' }}
          value={groupAmountText(value)}
          aria-invalid={invalid}
          onChange={(e) => onChange(cleanAmountText(e.target.value, currency))}
          onBlur={() => onChange(padAmountText(value, currency))}
        />
        <span aria-hidden="true" className="muted" style={{ position: 'absolute', left: 12, top: 9, fontWeight: 600 }}>
          {currency}
        </span>
      </div>
    </div>
  );
}
