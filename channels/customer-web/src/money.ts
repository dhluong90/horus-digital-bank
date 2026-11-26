// Money is currency plus integer minor units (API principle AP-12). Nothing here uses floating point.
export interface Money {
  currency: string;
  amountMinor: number;
}

/** ISO 4217 exponent. The POC runs on SGD; other codes are listed so a new currency never formats wrongly. */
const EXPONENT: Readonly<Record<string, number>> = { SGD: 2, USD: 2, EUR: 2, VND: 0, JPY: 0 };
const SYMBOL: Readonly<Record<string, string>> = { SGD: 'S$', USD: 'US$', EUR: '€' };

export function exponentOf(currency: string): number {
  return EXPONENT[currency] ?? 2;
}

function group(digits: string): string {
  return digits.replace(/\B(?=(\d{3})+(?!\d))/g, ',');
}

export interface MoneyParts {
  negative: boolean;
  symbol: string;
  whole: string;
  fraction: string;
}

export function moneyParts(money: Money): MoneyParts {
  if (!Number.isSafeInteger(money.amountMinor)) throw new RangeError('amountMinor must be a safe integer');
  const exp = exponentOf(money.currency);
  const minor = BigInt(money.amountMinor);
  const negative = minor < 0n;
  const abs = (negative ? -minor : minor).toString().padStart(exp + 1, '0');
  const whole = group(abs.slice(0, abs.length - exp));
  const fraction = exp === 0 ? '' : abs.slice(abs.length - exp);
  return { negative, symbol: SYMBOL[money.currency] ?? `${money.currency} `, whole, fraction };
}

/** "S$5,000.00" */
export function formatMoney(money: Money): string {
  const p = moneyParts(money);
  return `${p.negative ? '−' : ''}${p.symbol}${p.whole}${p.fraction ? `.${p.fraction}` : ''}`;
}

/** Typed digits ("200", "12.5") to minor units, or null when empty, zero or malformed. */
export function parseAmountInput(text: string, currency: string): number | null {
  const exp = exponentOf(currency);
  if (!/^\d*(\.\d*)?$/.test(text) || text === '' || text === '.') return null;
  const [whole = '', frac = ''] = text.split('.');
  if (frac.length > exp) return null;
  const minor = BigInt(`${whole || '0'}${frac.padEnd(exp, '0')}`);
  if (minor === 0n || minor > BigInt(Number.MAX_SAFE_INTEGER)) return null;
  return Number(minor);
}

/** Applies one keypad press to the typed text. Keeps at most `exp` decimals and nine whole digits. */
export function pressKey(text: string, key: string, currency: string): string {
  const exp = exponentOf(currency);
  if (key === 'back') return text.slice(0, -1);
  if (key === '.') return exp === 0 || text.includes('.') ? text : `${text || '0'}.`;
  if (!/^\d$/.test(key)) return text;
  const [whole = '', frac] = text.split('.');
  if (frac !== undefined) return frac.length >= exp ? text : `${text}${key}`;
  if (whole.length >= 9) return text;
  return whole === '0' || whole === '' ? key : `${whole}${key}`;
}
