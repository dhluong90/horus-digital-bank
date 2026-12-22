import { useState } from 'react';
import type { Corridor, CorridorRoute } from '../../api/overseasApi';
import { AmountPad } from '../../components/AmountPad';
import { AppBar, Dock, ErrorBanner } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { t, type MessageKey } from '../../i18n';
import { formatMoneyShort } from '../../money';
import { allFieldsOk, cleanCode, type FieldSpec, type Typed } from './logic';

/** Step 1: the countries the bank lists. Nothing here names a country. */
export function Countries({ corridors, loading, failed, onPick, onBack }: { corridors: readonly Corridor[]; loading: boolean; failed: boolean; onPick: (c: Corridor) => void; onBack: () => void }) {
  return (
    <div className="view">
      <AppBar title={t('os.title')} onBack={onBack} />
      <div className="content">
        <h2 className="pagetitle" style={{ marginTop: 4 }}>
          {t('os.where')}
        </h2>
        <p className="pagesub">{t('os.where.sub')}</p>
        {loading ? (
          <p className="muted" role="status">
            {t('os.loading')}
          </p>
        ) : null}
        {failed || (!loading && corridors.length === 0) ? <ErrorBanner>{t('os.none')}</ErrorBanner> : null}
        <div className="limlist">
          {corridors.map((c) => (
            <button key={c.country} type="button" className="vst" onClick={() => onPick(c)}>
              <span className="tile" aria-hidden="true">
                <b>{c.country}</b>
              </span>
              <span className="tx">
                <b>{c.name}</b>
                <span>{c.currency}</span>
              </span>
              <Icon name="chev" />
            </button>
          ))}
        </div>
      </div>
    </div>
  );
}

/** Step 2, only where a country has more than one way: how it travels and what the limit is. */
export function Routes({ corridor, onPick, onBack }: { corridor: Corridor; onPick: (r: CorridorRoute) => void; onBack: () => void }) {
  return (
    <div className="view">
      <AppBar title={corridor.name} onBack={onBack} />
      <div className="content">
        <h2 className="pagetitle" style={{ marginTop: 4 }}>
          {t('os.route.title')}
        </h2>
        <div className="limlist" style={{ marginTop: 16 }}>
          {corridor.routes.map((r) => (
            <button key={r.route} type="button" className="vst" onClick={() => onPick(r)}>
              <span className="tile sky" aria-hidden="true">
                <Icon name={r.route === 'PAYNOW_XB' ? 'plane' : 'bank'} />
              </span>
              <span className="tx">
                <b>{t(`os.route.${r.route}` as MessageKey)}</b>
                <span>{r.cap ? t('os.route.limit', { amount: formatMoneyShort(r.cap) }) : t(`os.route.${r.route}.sub` as MessageKey)}</span>
              </span>
              <Icon name="chev" />
            </button>
          ))}
        </div>
      </div>
    </div>
  );
}

const placeholderOf = (id: string, key: MessageKey) => (id === 'XB_PROXY' || id === 'XB_VPA' ? t(key) : '');

/** Bank transfer: the fields this corridor asks for, a format check only. */
export function WhoBank({ corridor, fields, typed, onTyped, onBack, onNext }: { corridor: Corridor; fields: readonly FieldSpec[]; typed: Typed; onTyped: (t: Typed) => void; onBack: () => void; onNext: () => void }) {
  const ok = allFieldsOk(fields, typed);
  return (
    <div className="view">
      <AppBar title={t('os.route.SWIFT')} onBack={onBack} />
      <form
        className="content"
        onSubmit={(e) => {
          e.preventDefault();
          if (ok) onNext();
        }}
      >
        <h2 className="pagetitle" style={{ marginTop: 4 }}>
          {t('os.who.title')}
        </h2>
        <p className="pagesub">{t('os.who.sub', { country: corridor.name })}</p>
        {fields.map((f) => {
          const id = `os-${f.id}`;
          return (
            <div key={f.id}>
              <label className="caps fieldlbl" htmlFor={id}>
                {t(`os.field.${f.id}` as MessageKey)}
              </label>
              <div className="field">
                <input
                  id={id}
                  autoComplete="off"
                  autoCapitalize={f.id.startsWith('BANK') || f.id === 'IBAN' ? 'characters' : 'words'}
                  value={typed[f.id] ?? ''}
                  onChange={(e) => onTyped({ ...typed, [f.id]: e.target.value })}
                />
              </div>
            </div>
          );
        })}
      </form>
      <Dock>
        <button type="button" className="btn primary" disabled={!ok} onClick={onNext}>
          {t('common.continue')}
        </button>
      </Dock>
    </div>
  );
}

/** PayNow link: the number or address, then the name behind it from the bank's own lookup. */
export function WhoProxy({ methods, method, value, checking, onMethod, onValue, onBack, onNext }: { methods: readonly string[]; method: string; value: string; checking: boolean; onMethod: (m: string) => void; onValue: (v: string) => void; onBack: () => void; onNext: () => void }) {
  const ok = cleanCode(value).length >= 4;
  return (
    <div className="view">
      <AppBar title={t('os.route.PAYNOW_XB')} onBack={onBack} />
      <form
        className="content"
        onSubmit={(e) => {
          e.preventDefault();
          if (ok && !checking) onNext();
        }}
      >
        <h2 className="pagetitle" style={{ marginTop: 4 }}>
          {t('os.who.title')}
        </h2>
        <p className="pagesub">{t('os.who.proxy.sub')}</p>
        {methods.length > 1 ? (
          <div className="seg" role="group" aria-label={t('os.who.title')}>
            {methods.map((m) => (
              <button key={m} type="button" aria-pressed={m === method} onClick={() => onMethod(m)}>
                {t(`os.id.${m}` as MessageKey)}
              </button>
            ))}
          </div>
        ) : null}
        <label className="caps fieldlbl" htmlFor="os-proxy">
          {t(`os.id.${method}` as MessageKey)}
        </label>
        <div className="field">
          <input id="os-proxy" autoComplete="off" placeholder={placeholderOf(method, `os.id.${method}.ph` as MessageKey)} value={value} onChange={(e) => onValue(e.target.value)} />
          {checking ? <span className="spin" role="status" aria-label={t('os.checking')} /> : null}
        </div>
      </form>
      <Dock>
        <button type="button" className="btn primary" disabled={!ok || checking} onClick={onNext}>
          {checking ? t('os.checking') : t('common.continue')}
        </button>
      </Dock>
    </div>
  );
}

/** The masked name the lookup found, to check before going on. */
export function NameFound({ name, masked, onBack, onNext }: { name: string; masked: string; onBack: () => void; onNext: () => void }) {
  return (
    <div className="view">
      <AppBar title={t('os.route.PAYNOW_XB')} onBack={onBack} />
      <div className="content">
        <div className="caps accent fieldlbl">{t('os.name.title')}</div>
        <div className="namecard">
          <div className="n" data-testid="lookup-name">
            {name}
          </div>
          <div className="s">{masked}</div>
        </div>
        <p className="hint">{t('os.name.looksRight')}</p>
      </div>
      <Dock>
        <button type="button" className="btn primary" onClick={onNext}>
          {t('common.continue')}
        </button>
      </Dock>
    </div>
  );
}

/** The purposes the corridor lists, one tap each. */
export function Purposes({ route, selected, onPick, onBack, onNext }: { route: CorridorRoute; selected: string | null; onPick: (code: string) => void; onBack: () => void; onNext: () => void }) {
  return (
    <div className="view">
      <AppBar title={t('os.route.SWIFT')} onBack={onBack} />
      <div className="content">
        <h2 className="pagetitle" style={{ marginTop: 4 }}>
          {t('os.purpose.title')}
        </h2>
        <p className="pagesub">{t('os.purpose.sub')}</p>
        <div className="opts tight" role="radiogroup" aria-label={t('os.purpose.title')}>
          {route.purposes.map((p) => {
            const code = p.code ?? '';
            const on = code === selected;
            return (
              <div key={code} className={on ? 'opt on' : 'opt'}>
                <button type="button" role="radio" aria-checked={on} className="optmain" onClick={() => onPick(code)}>
                  <span className={on ? 'radio on' : 'radio'}>{on ? <Icon name="check" /> : null}</span>
                  <span className="tx">{p.label ?? code}</span>
                </button>
              </div>
            );
          })}
        </div>
      </div>
      <Dock>
        <button type="button" className="btn primary" disabled={!selected} onClick={onNext}>
          {t('common.continue')}
        </button>
      </Dock>
    </div>
  );
}

/** What they get, in their currency. The quote then says what it costs. */
export function Amount({ currency, who, text, busy, error, onText, onBack, onNext }: { currency: string; who: string; text: string; busy: boolean; error: string | null; onText: (v: string) => void; onBack: () => void; onNext: () => void }) {
  const [touched, setTouched] = useState(false);
  const ok = text !== '' && Number(text) > 0;
  return (
    <div className="view">
      <AppBar title={t('os.amount.title')} onBack={onBack} />
      <div className="content amountwrap">
        <div className="who">
          <div className="caps">{t('acct.rowTo')}</div>
          <div className="n">{who}</div>
          <div className="s">{t('os.amount.sub', { currency })}</div>
        </div>
        <AmountPad
          text={text}
          currency={currency}
          onChange={(v) => {
            setTouched(true);
            onText(v);
          }}
        />
        {error && !touched ? <ErrorBanner>{error}</ErrorBanner> : null}
      </div>
      <Dock>
        <button type="button" className="btn primary" disabled={!ok || busy} onClick={onNext}>
          {busy ? t('os.amount.getting') : t('os.amount.rate')}
        </button>
      </Dock>
    </div>
  );
}
