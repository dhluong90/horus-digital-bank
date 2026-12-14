import { formatMoney, moneyParts, type Money as MoneyValue } from '../money';

/** Display-size money: small currency symbol, large whole part, small fraction, as in the approved design.
 *  Assistive tech and tests read the plain formatted string; the styled parts are visual only. */
export function MoneyDisplay({ money, className }: { money: MoneyValue; className?: string }) {
  const p = moneyParts(money);
  return (
    <span className={className}>
      <span className="sr-only">{formatMoney(money)}</span>
      <span aria-hidden="true">
        {p.negative ? '−' : ''}
        <small>{p.symbol}</small>
        {p.whole}
        {p.fraction ? <small>.{p.fraction}</small> : null}
      </span>
    </span>
  );
}

/** Money inside a line of text or a button: the symbol is set apart and smaller so "S$" never reads as a doubled sign.
 *  Assistive tech reads the plain formatted string. */
export function MoneyInline({ money }: { money: MoneyValue }) {
  const p = moneyParts(money);
  return (
    <>
      <span className="sr-only">{formatMoney(money)}</span>
      <span aria-hidden="true">
        {p.negative ? '−' : ''}
        <small className="sym">{p.symbol}</small>
        {p.whole}
        {p.fraction ? `.${p.fraction}` : ''}
      </span>
    </>
  );
}
