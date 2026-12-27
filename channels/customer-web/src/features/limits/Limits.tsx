import { StaleNote } from '../../components/StaleNote';
import { useRef, useState } from 'react';
import { ApiError } from '../../api/client';
import { useCancelLimitRaise, useCustomerLimits, useSetLimit } from '../../api/limitsApi';
import { bffWording } from '../../api/moneyLockApi';
import type { CustomerLimit, Money } from '../../api/types';
import { AmountPad } from '../../components/AmountPad';
import { AppBar, Dock, ErrorBanner } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { MoneyInline } from '../../components/Money';
import { NoticeView } from '../../components/NoticeView';
import { Outcome } from '../../components/Outcome';
import { formatDay, formatInstant } from '../../clock';
import { t, type MessageKey } from '../../i18n';
import { formatMoney, parseAmountInput, sharePercent } from '../../money';
import { FailureHint, FailureLine } from '../payacct/FailureLine';
import { useAttempt } from '../payacct/useAttempt';
import { ConfirmItsYou } from '../stepup/ConfirmItsYou';

type View =
  | { name: 'edit'; limit: CustomerLimit }
  | { name: 'stepup'; limit: CustomerLimit; asked: Money }
  | { name: 'lowered'; limit: CustomerLimit }
  | { name: 'waiting'; limit: CustomerLimit }
  | { name: 'notice'; body: string };

const TYPE_LABELS: Record<string, MessageKey> = {
  SG_P2P: 'limits.type.SG_P2P',
  SG_FAST: 'limits.type.SG_FAST',
  BILL_PAYMENT: 'limits.type.BILL_PAYMENT',
};
/** The bank's name of a type it added (#682), else the app's words. A type with neither reads "Daily limit"; the code never shows. */
const nameOf = (l: CustomerLimit) => l.displayName ?? t(TYPE_LABELS[l.limitType] ?? 'limits.type.other');

/** The figure that governs today: the limit the customer set, else the bank's own maximum. Both are the server's. */
const shownLimit = (l: CustomerLimit): Money | undefined => l.limit ?? l.bankMaximum;

/** The waiting raise as one line: the amount goes through MoneyInline so the symbol is set once. */
function Pending({ limit }: { limit: CustomerLimit }) {
  if (!limit.pendingLimit || !limit.pendingEffectiveAt) return null;
  return (
    <>
      {t('limits.pendingTo')} <MoneyInline money={limit.pendingLimit} /> {t('limits.pendingOn')} {formatInstant(limit.pendingEffectiveAt)}
    </>
  );
}

function Row({ limit, onOpen }: { limit: CustomerLimit; onOpen: () => void }) {
  const shown = shownLimit(limit);
  const used = limit.used ?? { currency: limit.currency, amountMinor: 0 };
  const pct = shown ? sharePercent(used, shown) : 0;
  return (
    <button type="button" className="limrow" onClick={onOpen}>
      <span className="top">
        <b>{nameOf(limit)}</b>
        <span className="amt">{shown ? <MoneyInline money={shown} /> : t('limits.noneSet')}</span>
        <Icon name="chev" />
      </span>
      <span className="gtrack" aria-hidden="true">
        <span className="gfill" style={{ width: `${pct}%` }} />
      </span>
      <span className="sub">
        <MoneyInline money={used} /> {t('limits.usedToday')}
      </span>
      {shown ? null : <span className="sub">{t('limits.bankStill')}</span>}
      {limit.pendingLimit && limit.pendingEffectiveAt ? (
        <span className="sub wait">
          <Icon name="clock" /> <span><Pending limit={limit} /></span>
        </span>
      ) : null}
    </button>
  );
}

/** Limits (screens 04 to 10): see each daily limit, lower it at once, or raise it with a check and a wait. */
export function Limits({ onExit }: { onExit: () => void }) {
  const limits = useCustomerLimits();
  const setLimit = useSetLimit();
  const cancelRaise = useCancelLimitRaise();
  const [view, setView] = useState<View | null>(null);
  const [text, setText] = useState('');
  const [overText, setOverText] = useState<string | null>(null);
  const attempt = useAttempt('change');
  const saveKey = useRef<string | null>(null);
  // One key per waiting raise, so trying again never cancels a later one or skips it.
  const keepKey = useRef({ raise: '', key: '' });

  const toList = () => {
    setView(null);
    setText('');
    setOverText(null);
    attempt.fresh();
    saveKey.current = null;
  };
  const afterSet = (next: CustomerLimit) => {
    saveKey.current = null;
    setView(next.pendingLimit && next.pendingEffectiveAt ? { name: 'waiting', limit: next } : { name: 'lowered', limit: next });
  };

  if (view?.name === 'notice') {
    return <NoticeView title={t('limits.refused.title')} body={view.body} tone="wait" icon="clock" primary={{ label: t('limits.refused.back'), onClick: toList }} secondary={{ label: t('common.done'), onClick: onExit }} />;
  }

  if (view?.name === 'stepup') {
    const { limit, asked } = view;
    return (
      <ConfirmItsYou
        action="CUSTOMER_LIMIT_RAISE"
        binding={{ limitType: limit.limitType, currency: asked.currency, amountMinor: String(asked.amountMinor) }}
        onToken={async (token, key) => {
          try {
            afterSet(await setLimit.mutateAsync({ limitType: limit.limitType, limit: asked, idempotencyKey: key, stepUpToken: token }));
          } catch (e) {
            // A refusal about the limit itself ends here with the BFF's own sentence; step-up problems stay on the sheet.
            const wording = bffWording(e);
            if (e instanceof ApiError && e.code?.startsWith('LIMIT_') && wording) return setView({ name: 'notice', body: wording });
            throw e;
          }
        }}
        // Cancelling the sheet changes nothing and calls nothing.
        onCancel={() => setView({ name: 'edit', limit })}
      />
    );
  }

  if (view?.name === 'lowered') {
    const { limit } = view;
    return (
      <Outcome
        kicker={t('limits.lowered.kicker')}
        title={t('limits.lowered.title')}
        sub={t('limits.lowered.sub', { name: nameOf(limit) })}
        rows={[
          [t('limits.row.new'), limit.limit ? formatMoney(limit.limit) : ''],
          [t('limits.row.starts'), t('limits.row.now')],
        ]}
        dock={
          <button type="button" className="btn primary" onClick={toList}>
            {t('limits.seeAll')}
          </button>
        }
      />
    );
  }

  if (view?.name === 'waiting') {
    const { limit } = view;
    const at = limit.pendingEffectiveAt ?? '';
    return (
      <Outcome
        kicker={t('limits.waiting.kicker')}
        icon="clock"
        title={t('limits.waiting.title', { day: formatDay(at) })}
        sub={limit.limit ? t('limits.waiting.sub', { amount: formatMoney(limit.limit) }) : ''}
        rows={[
          ...(limit.pendingLimit ? ([[t('limits.row.new'), formatMoney(limit.pendingLimit)]] as const) : []),
          [t('limits.row.starts'), formatInstant(at)],
          ...(limit.limit ? ([[t('limits.row.until'), formatMoney(limit.limit)]] as const) : []),
        ]}
        dock={
          <>
            <FailureLine notice={attempt.notice} />
            <button type="button" className="btn primary" onClick={toList}>
              {t('limits.seeAll')}
            </button>
            <button type="button" className="btn quiet" disabled={cancelRaise.isPending || attempt.waiting} onClick={() => keepLower(limit)}>
              {cancelRaise.isPending ? t('limits.keeping') : t('limits.keep')}
            </button>
          </>
        }
      />
    );
  }

  function keepLower(limit: CustomerLimit) {
    attempt.clear();
    const raise = `${limit.limitType} ${limit.pendingEffectiveAt ?? ''}`;
    if (raise !== keepKey.current.raise) keepKey.current = { raise, key: crypto.randomUUID() };
    cancelRaise.mutate(
      { limitType: limit.limitType, idempotencyKey: keepKey.current.key },
      {
        onSuccess: toList,
        onError: (e) => {
          attempt.fail(e, bffWording(e));
          if (e instanceof ApiError && (e.code === 'LIMIT_NO_RAISE_WAITING' || e.code === 'LIMIT_CHANGED')) void limits.refetch();
        },
      },
    );
  }

  if (view?.name === 'edit') {
    const { limit } = view;
    const money: Money | null = (() => {
      const minor = parseAmountInput(text, limit.currency);
      return minor ? { currency: limit.currency, amountMinor: minor } : null;
    })();
    // The bank maximum is judged by the server. After it refuses a number, Save stays off until the number changes.
    const refused = overText !== null && overText === text;
    const save = (token?: string) => {
      if (!money) return;
      saveKey.current ??= crypto.randomUUID();
      attempt.clear();
      setLimit.mutate(
        { limitType: limit.limitType, limit: money, idempotencyKey: saveKey.current, ...(token ? { stepUpToken: token } : {}) },
        {
          onSuccess: afterSet,
          onError: (e) => {
            if (e instanceof ApiError && e.code === 'STEP_UP_REQUIRED') {
              saveKey.current = null;
              return setView({ name: 'stepup', limit, asked: money });
            }
            const wording = bffWording(e);
            if (e instanceof ApiError && e.code === 'LIMIT_ABOVE_BANK_MAXIMUM') {
              saveKey.current = null;
              setOverText(text);
              return attempt.fail(e, limit.bankMaximum ? t('limits.over', { amount: formatMoney(limit.bankMaximum) }) : wording);
            }
            if (e instanceof ApiError && e.code?.startsWith('LIMIT_') && wording) return setView({ name: 'notice', body: wording });
            attempt.fail(e, wording);
          },
        },
      );
    };
    return (
      <div className="view">
        <AppBar title={t('limits.edit.title', { name: nameOf(limit) })} onBack={toList} />
        <div className="content amountwrap mlamount">
          <div className="caps" style={{ marginTop: 4 }}>
            {t('limits.edit.label')}
          </div>
          <AmountPad
            text={text}
            currency={limit.currency}
            onChange={(v) => {
              setText(v);
              attempt.fresh();
              saveKey.current = null;
            }}
          />
          {attempt.notice ? (
            <FailureHint notice={attempt.notice} />
          ) : (
            <p className="hint">{t('limits.edit.hint')}</p>
          )}
          <dl className="facts limfacts">
            {limit.limit ? (
              <div>
                <dt>{t('limits.now')}</dt>
                <dd>
                  <MoneyInline money={limit.limit} />
                </dd>
              </div>
            ) : null}
            {limit.bankMaximum ? (
              <div>
                <dt>{t('limits.bankMax')}</dt>
                <dd>
                  <MoneyInline money={limit.bankMaximum} />
                </dd>
              </div>
            ) : null}
          </dl>
          {limit.pendingLimit && limit.pendingEffectiveAt ? (
            <p className="hint mlwait">
              <Icon name="clock" />
              <span>
                <Pending limit={limit} />
              </span>
            </p>
          ) : null}
        </div>
        <Dock>
          <button type="button" className="btn primary" disabled={!money || refused || setLimit.isPending || attempt.waiting} onClick={() => save()}>
            {setLimit.isPending ? t('limits.saving') : t('limits.save')}
          </button>
          {limit.pendingLimit && limit.pendingEffectiveAt ? (
            <button type="button" className="btn quiet" disabled={cancelRaise.isPending || attempt.waiting} onClick={() => keepLower(limit)}>
              {cancelRaise.isPending ? t('limits.keeping') : t('limits.keep')}
            </button>
          ) : null}
        </Dock>
      </div>
    );
  }

  return (
    <div className="view">
      <AppBar title={t('limits.title')} onBack={onExit} />
      <div className="content">
        <h2 className="pagetitle">{t('limits.head')}</h2>
        <p className="pagesub">{t('limits.sub')}</p>
        <StaleNote of={[limits]} />
        {limits.isPending ? (
          <p className="hint" role="status">
            {t('common.loading')}
          </p>
        ) : limits.isError && (!limits.data || limits.error.code === 'FEATURE_NOT_ENABLED') ? (
          <>
            <ErrorBanner>{limits.error.code === 'FEATURE_NOT_ENABLED' ? t('limits.off') : (bffWording(limits.error) ?? t('limits.loadError'))}</ErrorBanner>
            {limits.error.code === 'FEATURE_NOT_ENABLED' ? null : (
              <Dock>
                <button type="button" className="btn primary" onClick={() => void limits.refetch()}>
                  {t('common.retry')}
                </button>
              </Dock>
            )}
          </>
        ) : (
          <div className="limlist">
            {limits.data.map((l) => (
              <Row key={l.limitType} limit={l} onOpen={() => setView({ name: 'edit', limit: l })} />
            ))}
          </div>
        )}
        <FailureLine notice={attempt.notice} />
      </div>
    </div>
  );
}
