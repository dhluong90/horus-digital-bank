import { useState, type FormEvent } from 'react';
import { useSession } from '../../auth/AuthContext';
import { ApiError, type Schemas } from '../../api/client';
import { appConfig, SCOPE } from '../../config';
import { Icon } from '../../components/Icon';
import { Link } from '../../components/Link';
import { MoneyInput } from '../../components/MoneyInput';
import { Panes } from '../../components/Shell';
import { Empty, LoadError, ProblemNote, Skeleton, Status } from '../../components/parts';
import { t, type MessageKey } from '../../i18n';
import { en } from '../../i18n/en';
import { limitTypeWord, word } from '../../labels';
import { formatMoney, parseAmountInput } from '../../money';
import { formatWhen } from '../../time';
import { useIntentKey, useKillSwitches, useLimitCaps, useProposeKillSwitch, useProposeLimit } from '../../api/queries';

type Form = 'limit' | 'switch';
type Cap = Schemas['BankLimitCap'];

/** Caps of one payment type sit together, the all-channels cap first, then each channel by name. */
export function sortCaps(caps: readonly Cap[]): Cap[] {
  const rank = (c: Cap) => (c.channel === 'ALL' ? 0 : 1);
  return [...caps].sort((a, b) => a.limitType.localeCompare(b.limitType) || rank(a) - rank(b) || a.channel.localeCompare(b.channel));
}

/** Caps grouped by limit type, in `sortCaps` order, so the type is named once over its channels. */
export function groupCaps(caps: readonly Cap[]): { limitType: string; caps: Cap[] }[] {
  const groups: { limitType: string; caps: Cap[] }[] = [];
  for (const c of sortCaps(caps)) {
    const last = groups[groups.length - 1];
    if (last && last.limitType === c.limitType) last.caps.push(c);
    else groups.push({ limitType: c.limitType, caps: [c] });
  }
  return groups;
}

/** Current caps and switches, and the two requests a maker can raise. Nothing changes until a second person approves. */
export function LimitsScreen() {
  const me = useSession();
  const caps = useLimitCaps();
  const switches = useKillSwitches();
  const [form, setForm] = useState<Form>('limit');
  const canRequest = me.scopes.has(SCOPE.make);
  const refused = (e: unknown) => e instanceof ApiError && e.status === 403;

  // The API refused both lists: one plain Blocked page, no form beside it.
  if (refused(caps.error) && refused(switches.error)) {
    return (
      <Panes area="limits">
        <div className="card">
          <LoadError error={caps.error} />
        </div>
      </Panes>
    );
  }

  const side = !canRequest ? undefined : (
    <>
      <div>
        <h2 className="sh">{t('limits.requestTitle')}</h2>
        <p className="hint">{t('limits.requestSub')}</p>
      </div>
      <div className="opts" role="radiogroup" aria-label={t('limits.requestTitle')}>
        {(['limit', 'switch'] as const).map((f) => (
          <button key={f} type="button" role="radio" aria-checked={form === f} className={`opt${form === f ? ' on' : ''}`} onClick={() => setForm(f)} data-testid={`form-${f}`}>
            <span className="r" />
            <span>
              <b>{t(f === 'limit' ? 'limits.formLimit' : 'limits.formSwitch')}</b>
              <small>{t(f === 'limit' ? 'limits.formLimitSub' : 'limits.formSwitchSub')}</small>
            </span>
          </button>
        ))}
      </div>
      {form === 'limit' ? <LimitForm knownTypes={[...new Set((caps.data?.data ?? []).map((c) => c.limitType))]} /> : switches.error ? <LoadError error={switches.error} /> : <SwitchForm paymentTypes={switches.data?.paymentTypes ?? []} current={switches.data?.data ?? []} />}
    </>
  );

  return (
    <Panes area="limits" side={side}>
      <div className="mh">
        <h1>{t('limits.title')}</h1>
        <p>{t(canRequest ? 'limits.sub' : 'limits.subRead')}</p>
      </div>
      <div className="card" style={{ marginBottom: 16 }}>
        <div className="ch">
          <h2>{t('limits.capsTitle')}</h2>
        </div>
        {caps.isLoading ? <Skeleton rows={2} /> : caps.error ? <LoadError error={caps.error} /> : (caps.data?.data.length ?? 0) === 0 ? (
          <Empty title={t('limits.capsEmpty')} />
        ) : (
          <table className="t">
            <thead>
              <tr>
                <th scope="col">{t('limits.colType')}</th>
                <th scope="col">{t('limits.colChannel')}</th>
                <th scope="col" className="r">{t('diff.daily')}</th>
                <th scope="col" className="r">{t('diff.perPayment')}</th>
                <th scope="col">{t('limits.colApproved')}</th>
              </tr>
            </thead>
            {groupCaps(caps.data?.data ?? []).map((group) => (
              <tbody key={group.limitType} data-testid="cap-group">
                {group.caps.map((c, i) => (
                  <tr key={`${c.limitType}/${c.channel}`} data-testid="cap-row">
                    {i === 0 ? (
                      <th scope="rowgroup" rowSpan={group.caps.length} className="grp">
                        <b>{limitTypeWord(c.limitType)}</b>
                      </th>
                    ) : null}
                    <td>{word('channel', c.channel)}</td>
                    <td className="r num">{formatMoney(c.dailyLimit)}</td>
                    <td className="r num">{formatMoney(c.perPaymentLimit)}</td>
                    <td>
                      <small>{formatWhen(c.approvedAt)}</small>
                    </td>
                  </tr>
                ))}
              </tbody>
            ))}
          </table>
        )}
      </div>
      <div className="card">
        <div className="ch">
          <h2>{t('limits.switchesTitle')}</h2>
        </div>
        {switches.isLoading ? <Skeleton rows={2} /> : switches.error ? <LoadError error={switches.error} /> : (switches.data?.data.length ?? 0) === 0 ? (
          <Empty title={t('limits.switchesEmpty')} />
        ) : (
          <table className="t">
            <thead>
              <tr>
                <th>{t('limits.colType')}</th>
                <th>{t('limits.colState')}</th>
                <th>{t('limits.colApproved')}</th>
              </tr>
            </thead>
            <tbody>
              {switches.data?.data.map((s) => (
                <tr key={s.paymentType}>
                  <td>
                    <b>{word('paymentType', s.paymentType)}</b>
                  </td>
                  <td>
                    <Status tone={s.killSwitch ? 'bad' : 'ok'}>{t(s.killSwitch ? 'diff.switchStopped' : 'diff.switchRunning')}</Status>
                    {(s.stops ?? []).map((stop) => (
                      <small key={stop.changeId} style={{ display: 'block' }} data-testid="stop-reason">
                        {stop.reason}
                      </small>
                    ))}
                  </td>
                  <td>
                    <small>{formatWhen(s.approvedAt)}</small>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </div>
    </Panes>
  );
}

function Sent() {
  return (
    <div className="note" role="status" data-testid="sent">
      <Icon name="check" size="sm" />
      <span>
        {t('limits.sent')} <Link to="/approvals">{t('limits.sentLink')}</Link>
      </span>
    </div>
  );
}

/** The types a limit can be asked for, each wording once: a bill has two codes (SG_BILL and BILL_PAYMENT) and one limit. */
export function limitTypeOptions(known: readonly string[], configured: readonly string[]): string[] {
  const byWord = new Map<string, string>();
  for (const code of [...known, ...configured]) {
    if (!byWord.has(limitTypeWord(code))) byWord.set(limitTypeWord(code), code);
  }
  return [...byWord.values()];
}

function LimitForm({ knownTypes }: { knownTypes: string[] }) {
  const currency = appConfig().currency;
  const [type, setType] = useState('');
  const [daily, setDaily] = useState('');
  const [per, setPer] = useState('');
  const [reason, setReason] = useState('');
  const propose = useProposeLimit();
  const intent = useIntentKey();
  const dailyMinor = parseAmountInput(daily, currency);
  const perMinor = parseAmountInput(per, currency);
  const ready = type.trim() !== '' && dailyMinor !== null && perMinor !== null && reason.trim() !== '';
  const types = limitTypeOptions(knownTypes, appConfig().paymentTypes);
  const submit = (e: FormEvent) => {
    e.preventDefault();
    if (!ready || dailyMinor === null || perMinor === null) return;
    propose.mutate(
      { key: intent.key(), body: { limitType: type, dailyLimit: { currency, amountMinor: dailyMinor }, perPaymentLimit: { currency, amountMinor: perMinor }, reason: reason.trim() } },
      { onSuccess: () => intent.done() },
    );
  };
  return (
    <form onSubmit={submit} style={{ display: 'grid', gap: 14 }} aria-label={t('limits.formLimit')}>
      <div className="field">
        <label htmlFor="limit-type">{t('limits.colType')}</label>
        <select id="limit-type" className="select input" value={type} onChange={(e) => setType(e.target.value)}>
          <option value="">{t('limits.choose')}</option>
          {types.map((x) => (
            <option key={x} value={x}>
              {limitTypeWord(x)}
            </option>
          ))}
        </select>
      </div>
      <MoneyInput id="limit-daily" label={t('diff.daily')} currency={currency} value={daily} onChange={setDaily} />
      <MoneyInput id="limit-per" label={t('diff.perPayment')} currency={currency} value={per} onChange={setPer} />
      <div className="field">
        <label htmlFor="limit-reason">{t('approvals.reason')}</label>
        <textarea id="limit-reason" className="input" maxLength={200} value={reason} onChange={(e) => setReason(e.target.value)} />
      </div>
      <button type="submit" className="btn primary block" disabled={!ready || propose.isPending} data-testid="send-limit">
        {t('action.sendForApproval')}
      </button>
      <ProblemNote error={propose.error} />
      {propose.isSuccess ? <Sent /> : null}
    </form>
  );
}

/** The types a switch can be set on, as the payments API lists them, in the order of their wording. */
export function switchTypeOptions(codes: readonly string[]): { code: string; label: string }[] {
  return codes.map((code) => ({ code, label: word('paymentType', code) })).sort((a, b) => a.label.localeCompare(b.label));
}

function SwitchForm({ paymentTypes, current }: { paymentTypes: readonly string[]; current: readonly { paymentType: string; killSwitch: boolean }[] }) {
  const [type, setType] = useState('');
  const [stop, setStop] = useState(true);
  const [reason, setReason] = useState('');
  const propose = useProposeKillSwitch();
  const intent = useIntentKey();
  const ready = type !== '' && reason.trim() !== '';
  const stoppedNow = current.some((s) => s.paymentType === type && s.killSwitch);
  const hint = `switchHint.${type}`;
  const submit = (e: FormEvent) => {
    e.preventDefault();
    if (!ready) return;
    propose.mutate({ key: intent.key(), body: { paymentType: type, killSwitch: stop, reason: reason.trim() } }, { onSuccess: () => intent.done() });
  };
  return (
    <form onSubmit={submit} style={{ display: 'grid', gap: 14 }} aria-label={t('limits.formSwitch')}>
      <div className="field">
        <label htmlFor="switch-type">{t('limits.colType')}</label>
        <select id="switch-type" className="select input" value={type} onChange={(e) => setType(e.target.value)}>
          <option value="">{t('limits.choose')}</option>
          {switchTypeOptions(paymentTypes).map((x) => (
            <option key={x.code} value={x.code}>
              {x.label}
            </option>
          ))}
        </select>
        {type ? (
          <span className="hint" data-testid="switch-now">
            {t('limits.now', { state: t(stoppedNow ? 'diff.switchStopped' : 'diff.switchRunning') })}
          </span>
        ) : null}
        {hint in en ? <span className="hint">{t(hint as MessageKey)}</span> : null}
      </div>
      <div className="opts" role="radiogroup" aria-label={t('limits.colState')}>
        {[true, false].map((v) => (
          <button key={String(v)} type="button" role="radio" aria-checked={stop === v} className={`opt${stop === v ? ' on' : ''}`} onClick={() => setStop(v)}>
            <span className="r" />
            <span>
              <b>{t(v ? 'limits.stop' : 'limits.resume')}</b>
              {v && stop ? <small data-testid="stop-leaves">{t('after.stop.leaves')}</small> : null}
            </span>
          </button>
        ))}
      </div>
      <div className="field">
        <label htmlFor="switch-reason">{t('approvals.reason')}</label>
        <textarea id="switch-reason" className="input" maxLength={200} value={reason} onChange={(e) => setReason(e.target.value)} />
      </div>
      <button type="submit" className="btn primary block" disabled={!ready || propose.isPending} data-testid="send-switch">
        {t(stop ? 'limits.askStop' : 'limits.askResume')}
      </button>
      <ProblemNote error={propose.error} />
      {propose.isSuccess ? <Sent /> : null}
    </form>
  );
}
