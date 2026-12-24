import { useState, type FormEvent } from 'react';
import { appConfig } from '../../config';
import { Icon } from '../../components/Icon';
import { Link } from '../../components/Link';
import { MoneyInput } from '../../components/MoneyInput';
import { Panes } from '../../components/Shell';
import { Empty, Kv, LoadError, Skeleton, Status } from '../../components/parts';
import { t } from '../../i18n';
import { orderTone, word } from '../../labels';
import { formatMoney, parseAmountInput } from '../../money';
import { navigate, useHistoryState } from '../../router';
import { formatWhen } from '../../time';
import { useSearch, type SearchParams } from '../../api/queries';
import { foundWords } from './found';

interface Typed {
  partyId?: string;
  reference?: string;
  amount?: string;
}

/** Find a payment by any one detail. What was typed lives in the history entry, never in the address: the back button works and no customer id reaches a log. */
export function SearchScreen() {
  const typed = useHistoryState<Typed>() ?? {};
  return <SearchBody key={JSON.stringify(typed)} typed={typed} />;
}

function SearchBody({ typed }: { typed: Typed }) {
  const currency = appConfig().currency;
  const [partyId, setParty] = useState(typed.partyId ?? '');
  const [reference, setReference] = useState(typed.reference ?? '');
  const [amount, setAmount] = useState(typed.amount ?? '');
  const [pick, setPick] = useState<string | null>(null);

  const active: SearchParams | null = (() => {
    const p: SearchParams & { amountMinor?: number } = {};
    if (typed.partyId) p.partyId = typed.partyId;
    if (typed.reference) p.reference = typed.reference;
    const minor = typed.amount ? parseAmountInput(typed.amount, currency) : null;
    if (minor !== null) p.amountMinor = minor;
    return Object.keys(p).length > 0 ? p : null;
  })();
  const result = useSearch(active);
  const hits = result.data?.data ?? [];
  const selected = hits.find((h) => h.paymentId === pick) ?? hits[0];

  const submit = (e: FormEvent) => {
    e.preventDefault();
    const next: Typed = {};
    if (partyId.trim()) next.partyId = partyId.trim();
    if (reference.trim()) next.reference = reference.trim();
    if (amount) next.amount = amount;
    setPick(null);
    navigate('/search', false, Object.keys(next).length > 0 ? next : {});
  };

  const list = (
    <form onSubmit={submit} aria-label={t('search.formTitle')}>
      <div className="phead">
        <h2>{t('search.formTitle')}</h2>
        <p>{t('search.formSub')}</p>
      </div>
      <div style={{ display: 'grid', gap: 16, padding: '0 20px 20px' }}>
        <div className="field">
          <label htmlFor="s-party">{t('search.customer')}</label>
          <input id="s-party" className="input" value={partyId} onChange={(e) => setParty(e.target.value)} />
        </div>
        <div className="field">
          <label htmlFor="s-ref">{t('search.reference')}</label>
          <input id="s-ref" className="input" placeholder={t('search.referenceHint')} value={reference} onChange={(e) => setReference(e.target.value)} />
        </div>
        <MoneyInput id="s-amount" label={t('search.amount')} currency={currency} value={amount} onChange={setAmount} />
        <button type="submit" className="btn primary block" data-testid="search-go">
          {t('search.go')}
        </button>
      </div>
    </form>
  );

  const side = selected ? (
    <>
      <div>
        <div className="caps">{word('paymentType', selected.paymentType)}</div>
        <div className="num" style={{ fontSize: 'var(--fs-num)', fontWeight: 600, letterSpacing: '-.02em' }}>
          {formatMoney({ currency: selected.currency, amountMinor: selected.amountMinor })}
        </div>
        <p className="hint">{t('search.toFrom', { from: selected.debtorName ?? '—', to: selected.creditorName ?? '—' })}</p>
      </div>
      <div>
        <Kv k={t('search.reference')}>{selected.hubReference ?? selected.endToEndId ?? selected.paymentId}</Kv>
        <Kv k={t('search.created')}>{formatWhen(selected.createdAt)}</Kv>
        <Kv k={t('search.status')}>
          <Status tone={orderTone(selected.status)}>{word('order.status', selected.status)}</Status>
        </Kv>
      </div>
      <Link to={`/trace/${encodeURIComponent(selected.paymentId)}`} className="btn primary block" data-testid="open-trace">
        {t('search.openTrace')}
      </Link>
      <Link to={`/evidence/${encodeURIComponent(selected.paymentId)}`} className="btn secondary block">
        {t('search.export')}
      </Link>
      <div className="note">
        <Icon name="eye" size="sm" />
        <span>{t('search.logged')}</span>
      </div>
    </>
  ) : (
    <div />
  );

  return (
    <Panes area="search" list={list} side={side}>
      <div className="mh">
        <h1>{t('search.results')}</h1>
        <p>{active ? (result.data ? foundWords(hits.length) : ' ') : t('search.prompt')}</p>
      </div>
      {result.isLoading ? <Skeleton /> : null}
      {result.error ? <LoadError error={result.error} /> : null}
      {active && result.data && hits.length === 0 ? (
        <div className="card">
          <Empty title={t('search.noneTitle')} text={t('search.noneText')} />
        </div>
      ) : null}
      {hits.length > 0 ? (
        <div className="card">
          <table className="t">
            <thead>
              <tr>
                <th>{t('search.colPayment')}</th>
                <th>{t('search.colTo')}</th>
                <th className="r">{t('search.colAmount')}</th>
                <th>{t('search.colStatus')}</th>
              </tr>
            </thead>
            <tbody>
              {hits.map((h) => (
                <tr key={h.paymentId} className={`click${selected?.paymentId === h.paymentId ? ' on' : ''}`} onClick={() => setPick(h.paymentId)} data-testid="hit">
                  <td className="ref">
                    <button type="button" onClick={() => setPick(h.paymentId)} style={{ font: 'inherit', fontWeight: 600 }}>
                      {h.hubReference ?? h.endToEndId ?? h.paymentId}
                    </button>
                    <small>{formatWhen(h.createdAt)}</small>
                  </td>
                  <td>
                    {h.creditorName ?? '—'}
                    <small>{word('paymentType', h.paymentType)}</small>
                  </td>
                  <td className="r num">
                    <b>{formatMoney({ currency: h.currency, amountMinor: h.amountMinor })}</b>
                  </td>
                  <td>
                    <Status tone={orderTone(h.status)}>{word('order.status', h.status)}</Status>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ) : null}
    </Panes>
  );
}
