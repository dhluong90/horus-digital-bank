import { StaleNote } from '../../components/StaleNote';
import { useEffect, useRef, useState } from 'react';
import { ApiError, isTooMany, isUnknown, NotSentError } from '../../api/client';
import { useDirectDebits, useGiroAction, type GiroAction } from '../../api/giroApi';
import type { Account, DirectDebit, Money } from '../../api/types';
import { AmountPad } from '../../components/AmountPad';
import { AppBar, Dock, ErrorBanner } from '../../components/Chrome';
import { BANK_TIME_ZONE } from '../../clock';
import { Icon } from '../../components/Icon';
import { MoneyInline } from '../../components/Money';
import { NoticeView } from '../../components/NoticeView';
import { Outcome } from '../../components/Outcome';
import { t } from '../../i18n';
import { formatMoney, parseAmountInput, toAmountInput } from '../../money';
import { maskReference } from '../bills/mask';
import { Row } from '../payacct/Sent';
import { ConfirmItsYou } from '../stepup/ConfirmItsYou';
import { useAttempt } from '../payacct/useAttempt';

type Screen =
  | { name: 'list' }
  | { name: 'request'; id: string }
  | { name: 'limit'; id: string }
  | { name: 'stepup'; id: string; what: 'approve' | 'raise' | 'cancel'; limit: Money }
  | { name: 'detail'; id: string; saved?: true }
  | { name: 'cancel'; id: string }
  | { name: 'approved'; who: string; limit: Money }
  | { name: 'declined'; who: string }
  | { name: 'cancelled'; who: string }
  | { name: 'notice'; body: string; back: Screen }
  | { name: 'held'; retry: () => void; back: Screen };

interface Props {
  accounts: ReadonlyArray<Account>;
  onExit: () => void;
}

const accountLine = (accounts: ReadonlyArray<Account>, id: string): string => {
  const a = accounts.find((x) => x.accountId === id);
  return a ? `${a.name} ••• ${a.maskedNumber}` : `••• ${id.slice(-4)}`;
};

const tile = (iso: string): [string, string] => {
  const d = new Date(iso);
  return [new Intl.DateTimeFormat('en-SG', { timeZone: BANK_TIME_ZONE, month: 'short' }).format(d), new Intl.DateTimeFormat('en-SG', { timeZone: BANK_TIME_ZONE, day: 'numeric' }).format(d)];
};
const longDay = (iso: string) => new Intl.DateTimeFormat('en-SG', { timeZone: BANK_TIME_ZONE, day: 'numeric', month: 'short', year: 'numeric' }).format(new Date(iso));

/** What went wrong, in plain words; no code reaches the screen. */
function wording(e: unknown): string {
  if (e instanceof ApiError) {
    switch (e.code) {
      case 'MANDATE_REQUEST_EXPIRED':
        return t('giro.expired');
      case 'MANDATE_LIMIT_EXCEEDS_REQUEST':
        return t('giro.exceeds');
      case 'MANDATE_STATE_CONFLICT':
      case 'MANDATE_NOT_FOUND':
        return t('giro.conflict');
      case 'MANDATE_RESULT_UNKNOWN':
        return t('giro.unknown');
    }
  }
  return t('giro.actionFail');
}

/** Direct debits (GIRO, eDDA): see requests, approve with a limit, change the limit, cancel. Step-up decisions are the server's; the screens follow D-112. */
export function DirectDebits(props: Props) {
  // The region is on the page before any text goes into it, and stays through every screen, so a screen reader hears what arrives.
  const [said, setSaid] = useState('');
  return (
    <>
      <div className="sr-only" role="status">
        {said}
      </div>
      <DirectDebitScreens {...props} onSaid={setSaid} />
    </>
  );
}

function DirectDebitScreens({ accounts, onExit, onSaid }: Props & { onSaid: (text: string) => void }) {
  const list = useDirectDebits();
  const act = useGiroAction();
  const attempt = useAttempt('change');
  const [screen, setScreen] = useState<Screen>({ name: 'list' });
  const savedNow = screen.name === 'detail' && screen.saved === true;
  useEffect(() => {
    onSaid(savedNow ? t('giro.limit.saved') : '');
  }, [savedNow, onSaid]);
  // The limit the customer is choosing for a request or an existing direct debit; null until they change it.
  const [chosen, setChosen] = useState<Money | null>(null);
  // One key per intent so a retry never acts twice.
  const keys = useRef<Record<string, string>>({});
  const keyFor = (k: string) => (keys.current[k] ??= crypto.randomUUID());
  /** A limit that was changed: choosing an earlier one again is a new request, so none of its old keys may answer for it. */
  const limitChanged = (id: string) => {
    for (const k of Object.keys(keys.current)) if (k.startsWith(`limit-${id}-`)) delete keys.current[k];
  };

  const all = list.data ?? [];
  const byId = (id: string) => all.find((d) => d.mandateId === id);
  const toList = () => {
    setChosen(null);
    setScreen({ name: 'list' });
  };

  /** `asks` is the code sheet, for a call that carries its token: if the token ran out before a retry, the customer confirms once more. */
  const run = async (key: string, action: GiroAction, ok: (after: DirectDebit) => void, back: Screen, asks?: Screen, again = false): Promise<void> => {
    if (!again) attempt.fresh();
    try {
      const after = await act.mutateAsync({ action, idempotencyKey: key });
      attempt.dismiss();
      ok(after);
    } catch (e) {
      const refusal = e instanceof ApiError ? e.code : undefined;
      // When the direct debit network did not answer, only the direct debit itself can say how it ended.
      if (refusal !== 'MANDATE_RESULT_UNKNOWN' && (isTooMany(e) || isUnknown(e) || e instanceof NotSentError)) {
        // The same key and token go again: if an earlier try was done after all, the bank answers with its result.
        attempt.fail(e);
        return setScreen({ name: 'held', retry: () => void run(key, action, ok, back, asks, true), back });
      }
      if (again && asks && refusal === 'STEP_UP_INVALID') return setScreen(asks);
      setScreen({ name: 'notice', body: wording(e), back });
    }
  };

  switch (screen.name) {
    case 'list': {
      const waiting = all.filter((d) => d.status === 'PENDING_APPROVAL');
      const active = all.filter((d) => d.status === 'ACTIVE');
      if (list.isLoadingError) {
        return (
          <div className="view">
            <AppBar title={t('giro.title')} onBack={onExit} />
            <div className="content">
              <ErrorBanner>{t('giro.loadFail')}</ErrorBanner>
              <button type="button" className="btn quiet" onClick={() => void list.refetch()}>
                {t('common.retry')}
              </button>
            </div>
          </div>
        );
      }
      if (list.isPending) {
        return (
          <div className="view">
            <AppBar title={t('giro.title')} onBack={onExit} />
            <div className="content">
              <div className="skeleton skelrow" aria-label={t('common.loading')} />
            </div>
          </div>
        );
      }
      if (!waiting.length && !active.length) {
        return (
          <div className="view">
            <AppBar title={t('giro.title')} onBack={onExit} />
            <div className="content">
              <div className="emptyst">
                <span className="tile">
                  <Icon name="wallet" />
                </span>
                <h2>{t('giro.empty.title')}</h2>
                <p>{t('giro.empty.body')}</p>
              </div>
            </div>
          </div>
        );
      }
      return (
        <div className="view">
          <AppBar title={t('giro.title')} onBack={onExit} />
          <div className="content">
            <StaleNote of={[list]} />
            <h2 className="pagetitle">{t('giro.line1')}</h2>
            <p className="pagesub">{t('giro.line2')}</p>
            {waiting.map((d) => (
              <button key={d.mandateId} type="button" className="vst" style={{ padding: '14px 16px' }} onClick={() => { setChosen(null); setScreen({ name: 'request', id: d.mandateId }); }}>
                <span className="tile">
                  <Icon name="wallet" />
                </span>
                <span className="tx">
                  <b>{d.billerName}</b>
                  <span>{t('giro.asks')}</span>
                </span>
                <Icon name="chev" />
              </button>
            ))}
            {waiting.length ? <p className="hint">{t('giro.lapse')}</p> : null}
            <div className="caps grouphead">{t('giro.active')}</div>
            {active.length ? (
              <ul className="panelcard">
                {active.map((d) => (
                  <li key={d.mandateId}>
                    <button type="button" className="lrow" onClick={() => { setChosen(null); setScreen({ name: 'detail', id: d.mandateId }); }}>
                      <span className="ring" aria-hidden="true">
                        {d.billerName.slice(0, 1)}
                      </span>
                      <span className="tx">
                        <b>{d.billerName}</b>
                        <span>{d.perDebitLimit ? t('giro.upTo', { amount: formatMoney(d.perDebitLimit) }) : ''}</span>
                      </span>
                      <Icon name="chev" />
                    </button>
                  </li>
                ))}
              </ul>
            ) : (
              <p className="hint">{t('giro.none')}</p>
            )}
          </div>
        </div>
      );
    }

    case 'request': {
      const d = byId(screen.id);
      if (!d) return <Gone onBack={toList} />;
      const limit = chosen ?? d.requestedLimit;
      return (
        <div className="view">
          <AppBar title={t('giro.request.title')} onBack={toList} />
          <div className="content">
            <div className="statehead">
              <span className="tile">
                <Icon name="wallet" />
              </span>
              <div>
                <h2>{t('giro.request.head', { name: d.billerName })}</h2>
                <p>{t('giro.request.sub')}</p>
              </div>
            </div>
            <dl className="panelcard" style={{ padding: '4px 16px' }}>
              <Row k={t('giro.row.from')} v={accountLine(accounts, d.accountId)} />
              {d.billerReference ? <Row k={t('giro.row.reference')} v={maskReference(d.billerReference)} /> : null}
              <Row k={t('giro.row.most')} v={formatMoney(limit)} />
              <Row k={t('giro.row.valid')} v={t('giro.row.validUntil')} />
            </dl>
            <button type="button" className="btn quiet" onClick={() => setScreen({ name: 'limit', id: d.mandateId })}>
              <Icon name="edit" />
              {t('giro.change')}
            </button>
          </div>
          <Dock>
            <button type="button" className="btn primary" onClick={() => setScreen({ name: 'stepup', id: d.mandateId, what: 'approve', limit })}>
              {t('giro.approve')}
            </button>
            <button
              type="button"
              className="btn quiet"
              disabled={act.isPending}
              onClick={() => void run(keyFor(`reject-${d.mandateId}`), { kind: 'reject', mandateId: d.mandateId }, () => setScreen({ name: 'declined', who: d.billerName }), screen)}
            >
              {t('giro.decline')}
            </button>
          </Dock>
        </div>
      );
    }

    case 'limit': {
      const d = byId(screen.id);
      if (!d) return <Gone onBack={toList} />;
      const isRequest = d.status === 'PENDING_APPROVAL';
      return (
        <LimitScreen
          cap={d.requestedLimit}
          start={chosen ?? (isRequest ? d.requestedLimit : (d.perDebitLimit ?? d.requestedLimit))}
          hint={t(isRequest ? 'giro.limit.hintApprove' : 'giro.limit.hintEdit')}
          onBack={() => setScreen(isRequest ? { name: 'request', id: d.mandateId } : { name: 'detail', id: d.mandateId })}
          onSave={(m) => {
            setChosen(m);
            if (isRequest) {
              setScreen({ name: 'request', id: d.mandateId });
              return;
            }
            const raise = m.amountMinor > (d.perDebitLimit?.amountMinor ?? 0);
            if (raise) return setScreen({ name: 'stepup', id: d.mandateId, what: 'raise', limit: m });
            void run(keyFor(`limit-${d.mandateId}-${m.amountMinor}`), { kind: 'set-limit', mandateId: d.mandateId, limit: m }, () => { limitChanged(d.mandateId); setChosen(null); setScreen({ name: 'detail', id: d.mandateId, saved: true }); }, { name: 'detail', id: d.mandateId });
          }}
        />
      );
    }

    case 'stepup': {
      const d = byId(screen.id);
      if (!d) return <Gone onBack={toList} />;
      const { what, limit } = screen;
      const binding = what === 'cancel' ? { mandateId: d.mandateId } : { mandateId: d.mandateId, currency: limit.currency, amountMinor: String(limit.amountMinor) };
      const back: Screen = what === 'approve' ? { name: 'request', id: d.mandateId } : { name: 'detail', id: d.mandateId };
      return (
        <ConfirmItsYou
          action={what === 'approve' ? 'MANDATE_APPROVE' : what === 'raise' ? 'MANDATE_LIMIT_RAISE' : 'MANDATE_CANCEL'}
          binding={binding}
          onCancel={() => setScreen(back)}
          onToken={async (token, key) => {
            const action: GiroAction =
              what === 'approve'
                ? { kind: 'approve', mandateId: d.mandateId, limit, stepUpToken: token }
                : what === 'raise'
                  ? { kind: 'set-limit', mandateId: d.mandateId, limit, stepUpToken: token }
                  : { kind: 'cancel', mandateId: d.mandateId, stepUpToken: token };
            await run(
              key,
              action,
              () => {
                setChosen(null);
                limitChanged(d.mandateId);
                if (what === 'approve') setScreen({ name: 'approved', who: d.billerName, limit });
                else if (what === 'raise') setScreen({ name: 'detail', id: d.mandateId, saved: true });
                else setScreen({ name: 'cancelled', who: d.billerName });
              },
              back,
              screen,
            );
          }}
        />
      );
    }

    case 'detail':
    case 'cancel': {
      const d = byId(screen.id);
      if (!d) return <Gone onBack={toList} />;
      const debits = [...d.recentDebits].sort((a, b) => b.advisedAt.localeCompare(a.advisedAt));
      return (
        <div className="view">
          <AppBar title={t('giro.detail.title')} onBack={toList} />
          <div className="content">
            <div className="phead">
              <span className="ring" aria-hidden="true">
                {d.billerName.slice(0, 1)}
              </span>
              <b>{d.billerName}</b>
              {d.decidedAt ? <span>{t('giro.detail.since', { date: longDay(d.decidedAt) })}</span> : null}
            </div>
            {screen.name === 'detail' && screen.saved ? (
              <p className="sline" style={{ marginBottom: 12 }} aria-hidden="true">
                <Icon name="check" />
                <span>{t('giro.limit.saved')}</span>
              </p>
            ) : null}
            {d.suspended ? <ErrorBanner>{t('giro.detail.suspended')}</ErrorBanner> : null}
            {d.cancelling ? <p className="hint">{t('giro.detail.cancelling')}</p> : null}
            <dl className="panelcard" style={{ padding: '4px 16px' }}>
              <Row k={t('giro.row.from')} v={accountLine(accounts, d.accountId)} />
              {d.billerReference ? <Row k={t('giro.row.reference')} v={maskReference(d.billerReference)} /> : null}
              {d.perDebitLimit ? <Row k={t('giro.row.most')} v={formatMoney(d.perDebitLimit)} /> : null}
              <Row k={t('giro.row.valid')} v={t('giro.row.validUntil')} />
            </dl>
            <div className="caps grouphead">{t('giro.detail.recent')}</div>
            {debits.length ? (
              <ul className="arows">
                {debits.map((x) => {
                  const [m, day] = tile(x.advisedAt);
                  const sub = x.outcome === 'REFUSED' ? t('giro.detail.refused') : x.disputeClaim ? t('giro.detail.dispute') : t('giro.detail.taken');
                  return (
                    <li key={x.debitId} className={x.outcome === 'REFUSED' ? 'arow skipped' : 'arow'}>
                      <span className="dtile" aria-hidden="true">
                        <small>{m}</small>
                        <b>{day}</b>
                      </span>
                      <span className="who">
                        {d.billerName}
                        <small>{sub}</small>
                      </span>
                      <span className="amt">
                        <MoneyInline money={{ currency: x.amount.currency, amountMinor: x.outcome === 'REFUSED' ? x.amount.amountMinor : -x.amount.amountMinor }} />
                      </span>
                    </li>
                  );
                })}
              </ul>
            ) : (
              <p className="hint">{t('giro.detail.noDebits')}</p>
            )}
          </div>
          {screen.name === 'cancel' ? (
            <div className="dupsheet" role="dialog" aria-modal="true" aria-labelledby="gcancel-h">
              <span className="grab" aria-hidden="true" />
              <h2 id="gcancel-h">{t('giro.cancel.title')}</h2>
              <p>{t('giro.cancel.body', { name: d.billerName })}</p>
              <button type="button" className="btn primary" onClick={() => setScreen({ name: 'stepup', id: d.mandateId, what: 'cancel', limit: d.perDebitLimit ?? d.requestedLimit })}>
                {t('giro.cancel.do')}
              </button>
              <button type="button" className="btn quiet" onClick={() => setScreen({ name: 'detail', id: d.mandateId })}>
                {t('giro.cancel.keep')}
              </button>
            </div>
          ) : (
            <Dock>
              <button type="button" className="btn outline" onClick={() => setScreen({ name: 'limit', id: d.mandateId })}>
                {t('giro.change')}
              </button>
              <button type="button" className="btn quiet" disabled={d.cancelling} onClick={() => setScreen({ name: 'cancel', id: d.mandateId })}>
                {t('giro.cancel')}
              </button>
            </Dock>
          )}
        </div>
      );
    }

    case 'approved':
      return (
        <Outcome
          kicker={t('giro.approved.kicker')}
          title={t('giro.approved.title')}
          sub={t('giro.approved.sub', { name: screen.who, amount: formatMoney(screen.limit) })}
          rows={[
            [t('giro.row.most'), formatMoney(screen.limit)],
            [t('giro.row.valid'), t('giro.row.validUntil')],
          ]}
          dock={<ListDock onList={toList} onDone={onExit} />}
        />
      );
    case 'declined':
      return (
        <Outcome
          kicker={t('giro.declined.kicker')}
          icon="info"
          title={t('giro.declined.title')}
          sub={t('giro.declined.sub')}
          rows={[
            [t('giro.row.organisation'), screen.who],
            [t('up.row.money'), t('up.row.notMoved')],
          ]}
          dock={<ListDock onList={toList} onDone={onExit} />}
        />
      );
    case 'cancelled':
      return (
        <Outcome
          kicker={t('giro.cancelled.kicker')}
          icon="info"
          title={t('giro.cancelled.title')}
          sub={t('giro.cancelled.sub', { name: screen.who })}
          rows={[
            [t('giro.row.organisation'), screen.who],
            [t('giro.row.next'), t('giro.row.refused')],
          ]}
          dock={<ListDock onList={toList} onDone={onExit} />}
        />
      );
    case 'held': {
      const { back, retry } = screen;
      // Said once when the call fails and once when the wait is over; nothing counts down in between.
      return (
        <NoticeView
          title={attempt.notice?.title ?? ''}
          body={attempt.notice?.body ?? ''}
          tone="wait"
          primary={{ label: t('common.retry'), disabled: attempt.waiting || act.isPending, onClick: retry }}
          secondary={{ label: t('common.back'), onClick: () => setScreen(back) }}
        />
      );
    }
    case 'notice': {
      const back = screen.back;
      return (
        <NoticeView
          title={t('giro.title')}
          body={screen.body}
          tone="wait"
          primary={{ label: t('giro.approved.see'), onClick: toList }}
          secondary={{ label: t('common.back'), onClick: () => setScreen(back) }}
        />
      );
    }
  }
}

function ListDock({ onList, onDone }: { onList: () => void; onDone: () => void }) {
  return (
    <>
      <button type="button" className="btn primary" onClick={onList}>
        {t('giro.approved.see')}
      </button>
      <button type="button" className="btn quiet" onClick={onDone}>
        {t('common.done')}
      </button>
    </>
  );
}

function Gone({ onBack }: { onBack: () => void }) {
  return (
    <div className="view">
      <AppBar title={t('giro.title')} onBack={onBack} />
      <div className="content">
        <ErrorBanner>{t('giro.conflict')}</ErrorBanner>
      </div>
    </div>
  );
}

/** The most the organisation may collect each time. Never above what they asked for; the server checks it again. */
function LimitScreen({ cap, start, hint, onSave, onBack }: { cap: Money; start: Money; hint: string; onSave: (m: Money) => void; onBack: () => void }) {
  const [text, setText] = useState(toAmountInput(start));
  const minor = parseAmountInput(text, cap.currency);
  const over = minor !== null && minor > cap.amountMinor;
  return (
    <div className="view">
      <AppBar title={t('giro.limit.title')} onBack={onBack} />
      <div className="content amountwrap">
        <div className="caps">{t('giro.limit.caps')}</div>
        <AmountPad text={text} currency={cap.currency} onChange={setText} />
        <p className={over ? 'hint error' : 'hint'} role={over ? 'alert' : undefined}>
          {over ? <Icon name="info" /> : null}
          {over ? t('giro.limit.over', { cap: formatMoney(cap) }) : hint}
        </p>
      </div>
      <Dock>
        <button type="button" className="btn primary" disabled={minor === null || over} onClick={() => minor !== null && onSave({ currency: cap.currency, amountMinor: minor })}>
          {t('giro.limit.save')}
        </button>
      </Dock>
    </div>
  );
}
