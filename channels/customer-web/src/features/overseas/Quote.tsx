import { useEffect, useState } from 'react';
import type { FxQuote } from '../../api/overseasApi';
import { AppBar, Dock, ErrorBanner } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { MoneyDisplay, MoneyInline } from '../../components/Money';
import { t, type MessageKey } from '../../i18n';
import { currencySymbol, formatMoney } from '../../money';
import { clockText, FEE_ORDER, holdPercent, secondsLeft, totalFor } from './logic';

type Bearer = (typeof FEE_ORDER)[number];

/** Time since the page opened, redrawn each second. The server still decides when a quote is over. */
export function useNow(active: boolean): number {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    if (!active) return;
    const id = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(id);
  }, [active]);
  return now;
}

function displayRate(q: FxQuote): string | null {
  const d = q.displayRate;
  if (!d?.baseCurrency || !d.quoteCurrency || !d.value) return null;
  return `1 ${currencySymbol(d.baseCurrency).trim()} = ${currencySymbol(d.quoteCurrency).trim()}${d.value}`;
}

interface Props {
  quote: FxQuote;
  bearer: Bearer;
  /** One line when the rate moved since the last one, shown once above the button. */
  moved: string | null;
  busy: boolean;
  error: string | null;
  onBearer: (b: Bearer) => void;
  onContinue: () => void;
  onNewRate: () => void;
  onBack: () => void;
}

/** The quote: what you pay, what they get, a countdown, and who pays the bank fees. Expiry is grey, never red. */
export function QuoteView({ quote, bearer, moved, busy, error, onBearer, onContinue, onNewRate, onBack }: Props) {
  const now = useNow(true);
  const left = secondsLeft(quote.expiresAt, now);
  const expired = left === 0;
  const pay = totalFor(quote, bearer);
  const chosen = quote.feeOptions.find((o) => o.chargeBearer === bearer);
  const options = FEE_ORDER.flatMap((b) => quote.feeOptions.filter((o) => o.chargeBearer === b));
  const rate = displayRate(quote);
  return (
    <div className="view">
      <AppBar title={t('os.quote.title')} onBack={onBack} />
      <div className="content">
        <section className={expired ? 'qcard expired' : 'qcard'} aria-label={t('os.quote.title')}>
          <div className="caps">{t('os.quote.youPay')}</div>
          {pay ? <MoneyDisplay money={pay} className="big disp" /> : null}
          <div className="qrow">
            <span>{t('os.quote.gets')}</span>
            <b>
              <MoneyInline money={quote.creditAmount} />
            </b>
          </div>
        </section>
        <div className="qhold" role="timer" aria-live="off">
          <div className="qhold-row">
            <span>{expired ? t('os.quote.expired') : t('os.quote.hold')}</span>
            <b aria-label={t('os.quote.timer', { time: clockText(left) })}>{clockText(left)}</b>
          </div>
          <div className="qbar" aria-hidden="true">
            <i style={{ width: `${expired ? 0 : holdPercent(quote, now)}%` }} />
          </div>
          {expired ? <p className="hint">{t('os.quote.expired.sub')}</p> : null}
        </div>
        {moved ? (
          <p className="hint qmoved" role="status">
            {moved}
          </p>
        ) : null}
        <div className="caps fieldlbl">{t('os.quote.fees')}</div>
        <div className={expired ? 'opts tight dim' : 'opts tight'} role="radiogroup" aria-label={t('os.quote.fees')}>
          {options.map((o) => {
            const b = o.chargeBearer as Bearer;
            const on = b === bearer;
            return (
              <div key={b} className={on ? 'opt on' : 'opt'}>
                <button type="button" role="radio" aria-checked={on} disabled={expired} className="optmain" onClick={() => onBearer(b)}>
                  <span className={on ? 'radio on' : 'radio'}>{on ? <Icon name="check" /> : null}</span>
                  <span className="tx">
                    {t(`os.fee.${b}` as MessageKey)}
                    <small>
                      {t(`os.fee.${b}.sub` as MessageKey)}
                      {o.estimate ? ` ${t('os.fee.estimate')}` : ''}
                    </small>
                  </span>
                  <span className="r">
                    <MoneyInline money={o.total} />
                  </span>
                </button>
              </div>
            );
          })}
        </div>
        <dl className="panelcard" style={{ padding: '4px 16px', marginTop: 16 }}>
          {rate ? (
            <div className="kv">
              <dt>{t('os.quote.rate')}</dt>
              <dd>{rate}</dd>
            </div>
          ) : null}
          <div className="kv">
            <dt>{t('os.quote.amount')}</dt>
            <dd>{formatMoney(quote.convertedAmount)}</dd>
          </div>
          {chosen ? (
            <div className="kv">
              <dt>{t('os.quote.ourFee')}</dt>
              <dd>{formatMoney(chosen.fee)}</dd>
            </div>
          ) : null}
          <div className="kv">
            <dt>{t('os.quote.banks')}</dt>
            <dd>{t(`os.quote.banks.${bearer}` as MessageKey)}</dd>
          </div>
        </dl>
        {error ? <ErrorBanner>{error}</ErrorBanner> : null}
      </div>
      <Dock>
        {expired ? (
          <button type="button" className="btn primary" disabled={busy} onClick={onNewRate}>
            {busy ? t('os.amount.getting') : t('os.quote.newRate')}
          </button>
        ) : (
          <button type="button" className="btn primary" disabled={busy || !pay} onClick={onContinue}>
            {busy ? t('os.quote.placing') : t('os.quote.continue')}
          </button>
        )}
      </Dock>
    </div>
  );
}
