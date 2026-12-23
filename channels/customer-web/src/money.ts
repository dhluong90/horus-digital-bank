// Money is currency plus integer minor units (API principle AP-12). Nothing here uses floating point.
export interface Money {
  currency: string;
  amountMinor: number;
}

/** ISO 4217 exponent. The POC runs on SGD; other codes are listed so a new currency never formats wrongly. */
const EXPONENT: Readonly<Record<string, number>> = { SGD: 2, USD: 2, EUR: 2, GBP: 2, INR: 2, MYR: 2, THB: 2, VND: 0, JPY: 0 };
const SYMBOL: Readonly<Record<string, string>> = { SGD: 'S$', USD: 'US$', EUR: '€', GBP: '£', INR: '₹', MYR: 'RM', THB: '฿' };

/** "S$", "US$", "₹"; an unlisted code is its letters and a space. */
export const currencySymbol = (currency: string): string => SYMBOL[currency] ?? `${currency} `;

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

/** "S$2,800" when the cents are zero, otherwise "S$2,800.50". For headlines and buttons. */
export function formatMoneyShort(money: Money): string {
  const p = moneyParts(money);
  const fraction = /^0*$/.test(p.fraction) ? '' : `.${p.fraction}`;
  return `${p.negative ? '−' : ''}${p.symbol}${p.whole}${fraction}`;
}

/** Minor units back to keypad text ("2800", "2800.50"), so a known amount can prefill the amount step. */
export function toAmountInput(money: Money): string {
  if (!Number.isSafeInteger(money.amountMinor) || money.amountMinor < 0) throw new RangeError('amountMinor must be a non-negative safe integer');
  const exp = exponentOf(money.currency);
  const digits = BigInt(money.amountMinor).toString().padStart(exp + 1, '0');
  const whole = digits.slice(0, digits.length - exp);
  const fraction = exp === 0 ? '' : digits.slice(digits.length - exp);
  return /^0*$/.test(fraction) ? whole : `${whole}.${fraction}`;
}

/** Share of `part` in `whole` as a percentage for drawing (0 to 100, one decimal), in integer arithmetic. */
export function sharePercent(part: Money, whole: Money): number {
  if (whole.amountMinor <= 0) return 0;
  const tenths = (BigInt(Math.max(0, part.amountMinor)) * 1000n) / BigInt(whole.amountMinor);
  const clamped = tenths > 1000n ? 1000n : tenths;
  return Number(clamped) / 10;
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
