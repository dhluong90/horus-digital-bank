import { useState } from 'react';
import type { ProxyMethod } from '../../api/proxyApi';
import { AppBar, Dock } from '../../components/Chrome';
import { t, type MessageKey } from '../../i18n';

export interface ProxyDraft {
  method: ProxyMethod;
  /** Digits for a mobile number, characters for an NRIC/FIN or UEN. */
  text: string;
}

const TYPES: ReadonlyArray<{ method: ProxyMethod; label: MessageKey; ph: MessageKey }> = [
  { method: 'PAYNOW_MOBILE', label: 'pn.mobile', ph: 'pn.mobilePh' },
  { method: 'PAYNOW_NRIC', label: 'pn.nric', ph: 'pn.nricPh' },
  { method: 'PAYNOW_UEN', label: 'pn.uen', ph: 'pn.uenPh' },
];

/** The proxy as the API wants it: a mobile number in E.164, an NRIC/FIN or UEN in capitals. */
export function proxyValueOf(d: ProxyDraft): string {
  return d.method === 'PAYNOW_MOBILE' ? `+65${d.text}` : d.text.trim().toUpperCase();
}

/** Only a format check: eight digits for a mobile, nine or more characters for the others. The server decides the rest. */
function formatOk(d: ProxyDraft): boolean {
  return d.method === 'PAYNOW_MOBILE' ? /^\d{8}$/.test(d.text) : d.text.trim().length >= 9;
}

const group = (digits: string) => (digits.length > 4 ? `${digits.slice(0, 4)} ${digits.slice(4)}` : digits);

export function ProxyEntry(props: { title: string; methods: readonly ProxyMethod[]; draft: ProxyDraft; onDraft: (d: ProxyDraft) => void; checking: boolean; onBack: () => void; onNext: () => void }) {
  const { draft } = props;
  const types = TYPES.filter((x) => props.methods.includes(x.method));
  const type = TYPES.find((x) => x.method === draft.method) ?? TYPES[0]!;
  const mobile = draft.method === 'PAYNOW_MOBILE';
  const ok = formatOk(draft);
  const [left, setLeft] = useState(false);
  // Said when the customer leaves the field with 1 to 7 digits; it takes the place of the hint and goes at 8.
  const tooShort = mobile && left && draft.text.length > 0 && draft.text.length < 8;
  return (
    <div className="view">
      <AppBar title={props.title} onBack={props.onBack} />
      <form
        className="content"
        onSubmit={(e) => {
          e.preventDefault();
          if (ok && !props.checking) props.onNext();
        }}
      >
        {types.length > 1 ? (
          <div className="seg" role="group" aria-label={t('pn.typeLabel')}>
            {types.map((x) => (
              <button key={x.method} type="button" aria-pressed={x.method === draft.method} onClick={() => { setLeft(false); props.onDraft({ method: x.method, text: '' }); }}>
                {t(x.label)}
              </button>
            ))}
          </div>
        ) : null}
        <label className="caps fieldlbl" htmlFor="proxy-value">
          {t(type.label)}
        </label>
        <div className="field">
          {mobile ? <span className="prefix">+65</span> : null}
          <input
            id="proxy-value"
            autoComplete="off"
            autoCapitalize="characters"
            inputMode={mobile ? 'numeric' : 'text'}
            maxLength={mobile ? 9 : 12}
            placeholder={t(type.ph)}
            value={mobile ? group(draft.text) : draft.text}
            aria-describedby="proxy-hint"
            aria-invalid={tooShort ? true : undefined}
            onFocus={() => setLeft(false)}
            onBlur={() => setLeft(true)}
            onChange={(e) => props.onDraft({ ...draft, text: mobile ? e.target.value.replace(/\D/g, '').slice(0, 8) : e.target.value.toUpperCase().replace(/\s/g, '') })}
          />
        </div>
        <p id="proxy-hint" className={tooShort ? 'hint error' : 'hint'}>
          {tooShort ? t('pn.mobileBad') : t('pn.hint')}
        </p>
      </form>
      <Dock>
        <button type="button" className="btn primary" disabled={!ok || props.checking} onClick={props.onNext}>
          {props.checking ? t('pn.checking') : t('pn.check')}
        </button>
      </Dock>
    </div>
  );
}
