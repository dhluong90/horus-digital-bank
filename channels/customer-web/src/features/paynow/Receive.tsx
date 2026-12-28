import { StaleNote } from '../../components/StaleNote';
import { useRef, useState } from 'react';
import { ApiError, isTooMany, isUnknown } from '../../api/client';
import { useRegisterProxy, useRegistrations, useRemoveRegistration } from '../../api/proxyApi';
import type { Account, ProxyRegistration } from '../../api/types';
import { AppBar, Dock, ErrorBanner } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { NoticeView } from '../../components/NoticeView';
import { t } from '../../i18n';
import { noticeFor, type Notice } from '../payacct/problems';
import { FailureLine } from '../payacct/FailureLine';
import { useAttempt } from '../payacct/useAttempt';
import { ConfirmItsYou } from '../stepup/ConfirmItsYou';

type Kind = 'MOBILE' | 'NRIC';
type View = { name: 'main' } | { name: 'stepup' } | { name: 'done'; reg: ProxyRegistration } | { name: 'remove'; reg: ProxyRegistration } | { name: 'notice'; notice: Notice };

/** The value the API wants: a mobile number in E.164, an NRIC/FIN in capitals. */
const valueOf = (kind: Kind, text: string) => (kind === 'MOBILE' ? `+65${text}` : text.trim().toUpperCase());
const formatOk = (kind: Kind, text: string) => (kind === 'MOBILE' ? /^\d{8}$/.test(text) : text.trim().length === 9);
const kindLabel = (k: string) => t(k === 'MOBILE' ? 'pn.mobile' : 'pn.nric');
const accountLabel = (accounts: ReadonlyArray<Account>, id: string) => {
  const a = accounts.find((x) => x.accountId === id);
  return a ? `${a.name} ••• ${a.maskedNumber}` : id;
};

/** Receive with PayNow (screens 41 to 48): link a mobile number or NRIC to an account, and remove a link. */
export function Receive({ accounts, onExit }: { accounts: ReadonlyArray<Account>; onExit: () => void }) {
  const regs = useRegistrations();
  const register = useRegisterProxy();
  const remove = useRemoveRegistration();
  const removing = useAttempt('change');
  const removeKey = useRef(crypto.randomUUID());
  const [view, setView] = useState<View>({ name: 'main' });
  const [kind, setKind] = useState<Kind>('MOBILE');
  const [text, setText] = useState('');
  const [left, setLeft] = useState(false);
  const [accountId, setAccountId] = useState(accounts[0]?.accountId ?? '');

  const ok = formatOk(kind, text) && accountId !== '';
  // Said when the customer leaves the field with 1 to 7 digits; it goes at 8.
  const tooShort = kind === 'MOBILE' && left && text.length > 0 && text.length < 8;

  if (view.name === 'notice') {
    return (
      <NoticeView
        title={view.notice.title}
        body={view.notice.body}
        tone={view.notice.tone}
        primary={{ label: t('common.back'), onClick: () => setView({ name: 'main' }) }}
        secondary={{ label: t('reject.close'), onClick: onExit }}
      />
    );
  }

  if (view.name === 'stepup') {
    const value = valueOf(kind, text);
    return (
      <ConfirmItsYou
        action="PROXY_REGISTER"
        binding={{ proxyType: kind, proxyValue: value, accountId }}
        onToken={async (token, key) => {
          try {
            const reg = await register.mutateAsync({ body: { proxyType: kind, proxyValue: value, accountId, stepUpToken: token }, idempotencyKey: key });
            setText('');
            setView({ name: 'done', reg });
          } catch (e) {
            // A refusal about the number itself ends here with its own plain screen; step-up problems stay on the sheet.
            if (e instanceof ApiError && e.code?.startsWith('PROXY_') && !isTooMany(e) && !isUnknown(e)) return setView({ name: 'notice', notice: noticeFor(e, 'change') });
            throw e;
          }
        }}
        onCancel={() => setView({ name: 'main' })}
      />
    );
  }

  if (view.name === 'done') {
    return (
      <div className="view">
        <div className="content">
          <div className="oc">
            <div className="terminus">
              <Icon name="check" />
            </div>
            <div className="caps accent">{t('rg.linked')}</div>
            <h2 className="disp" style={{ margin: '8px 0 0' }}>
              {t('rg.done')}
            </h2>
            <div className="to">{t('rg.doneBody', { proxy: view.reg.maskedProxy, account: accountLabel(accounts, view.reg.accountId) })}</div>
            <p className="hint">{t('rg.payers', { name: view.reg.maskedName })}</p>
          </div>
        </div>
        <Dock>
          <button type="button" className="btn primary" onClick={() => setView({ name: 'main' })}>
            {t('common.done')}
          </button>
        </Dock>
      </div>
    );
  }

  if (view.name === 'remove') {
    const reg = view.reg;
    return (
      <div className="view">
        <AppBar title={t('rg.remove')} onBack={() => setView({ name: 'main' })} />
        <div className="content">
          <div className="payeehead">
            <h2>{t('rg.removeTitle')}</h2>
            <p>{t('rg.removeBody', { proxy: reg.maskedProxy })}</p>
          </div>
          <FailureLine notice={removing.notice} />
        </div>
        <Dock>
          <button type="button" className="btn primary" onClick={() => setView({ name: 'main' })}>
            {t('rg.removeKeep')}
          </button>
          <button
            type="button"
            className="btn dangerquiet"
            disabled={remove.isPending || removing.waiting}
            onClick={() => {
              removing.clear();
              remove.mutate(
                { registrationId: reg.registrationId, idempotencyKey: removeKey.current },
                {
                  onSuccess: () => setView({ name: 'main' }),
                  onError: (e) => {
                    if (e.code === 'PROXY_REGISTRATION_NOT_FOUND') setView({ name: 'main' });
                    else removing.fail(e, t('rg.removeFail'));
                  },
                },
              );
            }}
          >
            {remove.isPending ? t('rg.removing') : t('rg.remove')}
          </button>
        </Dock>
      </div>
    );
  }

  return (
    <div className="view">
      <AppBar title={t('rg.title')} onBack={onExit} />
      <div className="content">
        <div className="payeehead">
          <h2>{t('rg.head')}</h2>
          <p>{t('rg.sub')}</p>
        </div>
        <div className="caps fieldlbl">{t('rg.linked')}</div>
        <StaleNote of={[regs]} />
        {regs.isLoadingError ? (
          <ErrorBanner>{t('rg.loadError')}</ErrorBanner>
        ) : regs.data && regs.data.length > 0 ? (
          <ul className="panelcard" style={{ padding: '0 16px' }} aria-label={t('rg.linked')}>
            {regs.data.map((r) => (
              <li key={r.registrationId} className="regrow">
                <span className="tx">
                  <b>
                    {kindLabel(r.proxyType)} {r.maskedProxy}
                  </b>
                  <span>{accountLabel(accounts, r.accountId)}</span>
                </span>
                <button type="button" className="btn quiet small" onClick={() => { removing.fresh(); removeKey.current = crypto.randomUUID(); setView({ name: 'remove', reg: r }); }}>
                  {t('rg.remove')}
                </button>
              </li>
            ))}
          </ul>
        ) : (
          <p className="hint">{regs.isPending ? t('common.loading') : t('rg.none')}</p>
        )}

        <div className="seg" role="group" aria-label={t('rg.type')} style={{ marginTop: 20 }}>
          {(['MOBILE', 'NRIC'] as const).map((k) => (
            <button key={k} type="button" aria-pressed={k === kind} onClick={() => { setKind(k); setText(''); setLeft(false); }}>
              {kindLabel(k)}
            </button>
          ))}
        </div>
        <label className="caps fieldlbl" htmlFor="rg-value">
          {t('rg.value')}
        </label>
        <div className="field">
          {kind === 'MOBILE' ? <span className="prefix">+65</span> : null}
          <input
            id="rg-value"
            autoComplete="off"
            inputMode={kind === 'MOBILE' ? 'numeric' : 'text'}
            maxLength={kind === 'MOBILE' ? 8 : 9}
            placeholder={t(kind === 'MOBILE' ? 'pn.mobilePh' : 'pn.nricPh')}
            value={text}
            aria-invalid={tooShort ? true : undefined}
            aria-describedby={tooShort ? 'rg-value-bad' : undefined}
            onFocus={() => setLeft(false)}
            onBlur={() => setLeft(true)}
            onChange={(e) => setText(kind === 'MOBILE' ? e.target.value.replace(/\D/g, '') : e.target.value.toUpperCase().replace(/\s/g, ''))}
          />
        </div>
        {tooShort ? (
          <p id="rg-value-bad" className="hint error">
            {t('pn.mobileBad')}
          </p>
        ) : null}
        {accounts.length > 1 ? (
          <>
            <div className="caps fieldlbl">{t('rg.goesTo')}</div>
            <ul className="panelcard" aria-label={t('rg.goesTo')}>
              {accounts.map((a) => {
                const on = a.accountId === accountId;
                return (
                  <li key={a.accountId}>
                    <button type="button" className="lrow" aria-pressed={on} onClick={() => setAccountId(a.accountId)}>
                      <span className="tx">
                        <b>
                          {a.name} ••• {a.maskedNumber}
                        </b>
                      </span>
                      <span className={on ? 'radio on' : 'radio'}>{on ? <Icon name="check" /> : null}</span>
                    </button>
                  </li>
                );
              })}
            </ul>
          </>
        ) : null}
      </div>
      <Dock>
        <button type="button" className="btn primary" disabled={!ok || register.isPending} onClick={() => setView({ name: 'stepup' })}>
          {t('rg.link')}
        </button>
      </Dock>
    </div>
  );
}
