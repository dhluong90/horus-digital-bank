import { useEffect, useRef, useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { bffWording, useCancelUnlock, useLockFunds, useMoneyLockAvailability, useMoneyLockById, useMoneyLocks, useRequestUnlock, useUnlockWaitHours } from '../../api/moneyLockApi';
import { ApiError } from '../../api/client';
import { keys } from '../../api/queries';
import { moneyLockKeys } from '../../api/moneyLockApi';
import type { Account, Money, MoneyLock as Lock } from '../../api/types';
import { AmountPad } from '../../components/AmountPad';
import { AppBar, Dock, ErrorBanner } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { MoneyInline } from '../../components/Money';
import { NoticeView } from '../../components/NoticeView';
import { Outcome, Rows } from '../../components/Outcome';
import { formatInstant } from '../../clock';
import { t } from '../../i18n';
import { formatMoney, parseAmountInput } from '../../money';
import { FailureHint, FailureLine } from '../payacct/FailureLine';
import { useAttempt } from '../payacct/useAttempt';
import { ConfirmItsYou } from '../stepup/ConfirmItsYou';

type View =
  | { name: 'amount' }
  | { name: 'locked'; lock: Lock }
  | { name: 'stepup'; lock: Lock }
  | { name: 'waiting'; lock: Lock }
  | { name: 'notice'; body: string };

const accountOf = (accounts: ReadonlyArray<Account>, id: string) => accounts.find((a) => a.accountId === id);
const label = (a: Account | undefined, id: string) => (a ? `${a.name} ••• ${a.maskedNumber}` : id);

function Head({ title, sub }: { title: string; sub: string }) {
  return (
    <div className="mlhead">
      <span className="tile">
        <Icon name="lock" />
      </span>
      <div>
        <h2>{title}</h2>
        <p>{sub}</p>
      </div>
    </div>
  );
}

/** Figures as the BFF sent them; a row is left out when the BFF did not send it. */
function lockRows(lock: Lock, account: Account | undefined): Array<readonly [string, string]> {
  const rows: Array<readonly [string, string]> = [];
  if (lock.balance) rows.push([account?.name ?? t('ml.row.account'), formatMoney(lock.balance)]);
  rows.push([t('ml.row.locked'), formatMoney(lock.amount)]);
  if (lock.availableBalance) rows.push([t('ml.row.available'), formatMoney(lock.availableBalance)]);
  return rows;
}

const hoursText = (hours: number) => t(hours === 1 ? 'ml.hours.one' : 'ml.hours.other', { n: String(hours) });

/** Screen 35: the lock is read back as released, and the figures are the account's own as the Money Lock availability read gives them. */
function Unlocked({ lockId, accountId, accounts, onExit }: { lockId: string; accountId: string; accounts: ReadonlyArray<Account>; onExit: () => void }) {
  const qc = useQueryClient();
  const released = useMoneyLockById(lockId);
  const availability = useMoneyLockAvailability(accountId);
  // The home figures changed with the release; read them again once, after the screen is shown.
  useEffect(() => {
    void qc.invalidateQueries({ queryKey: keys.home });
  }, [qc]);
  const a = availability.data;
  const rows: Array<readonly [string, string]> = a ? [[accountOf(accounts, accountId)?.name ?? t('ml.row.balance'), formatMoney(a.balance)], [t('ml.row.available'), formatMoney(a.availableBalance)]] : [];
  return (
    <Outcome
      kicker={t('ml.unlocked.kicker')}
      title={t('ml.unlocked.title')}
      sub={released.data?.status === 'RELEASED' ? t('ml.unlocked.sub') : ''}
      rows={rows}
      dock={
        <button type="button" className="btn primary" onClick={onExit}>
          {t('common.done')}
        </button>
      }
    />
  );
}

/** Money Lock (screens 29 to 35): lock an amount, see it, ask to unlock with step-up, wait, or keep it locked. */
export function MoneyLock({ accounts, onExit }: { accounts: ReadonlyArray<Account>; onExit: () => void }) {
  const qc = useQueryClient();
  const locks = useMoneyLocks();
  const lockFunds = useLockFunds();
  const requestUnlock = useRequestUnlock();
  const cancelUnlock = useCancelUnlock();
  const [view, setView] = useState<View | null>(null);
  const [text, setText] = useState('');
  const locking = useAttempt('change');
  const keeping = useAttempt('change');
  // One key per unlock request, so trying again never answers for a later one.
  const keepKey = useRef({ unlock: '', key: '' });
  const lockKey = useRef<string | null>(null);
  const seenUnlocking = useRef<{ lockId: string; accountId: string } | null>(null);
  // Kept from the start: accounts read again in another order must not change whose money is locked.
  const [sourceId] = useState(accounts[0]?.accountId);
  const source = accounts.find((a) => a.accountId === sourceId) ?? accounts[0];
  const waitHours = useUnlockWaitHours();
  const availability = useMoneyLockAvailability(source?.accountId);

  const active = locks.data?.[0];
  // The unlock time is an instant from the server; read again when it passes so the lock ends on screen.
  useEffect(() => {
    if (active?.status === 'UNLOCKING') seenUnlocking.current = { lockId: active.lockId, accountId: active.accountId };
    if (active?.status !== 'UNLOCKING' || !active.unlockAt) return;
    const ms = Date.parse(active.unlockAt) - Date.now() + 1000;
    if (!Number.isFinite(ms) || ms > 2 ** 31 - 1) return;
    const id = setTimeout(() => void locks.refetch(), Math.max(ms, 0));
    return () => clearTimeout(id);
  }, [active?.status, active?.unlockAt]); // eslint-disable-line react-hooks/exhaustive-deps

  const back = () => {
    setView(null);
    keeping.clear();
  };

  if (view?.name === 'notice') {
    return <NoticeView title={t('ml.refused.title')} body={view.body} tone="wait" icon="lock" primary={{ label: t('ml.refused.back'), onClick: back }} secondary={{ label: t('common.done'), onClick: onExit }} />;
  }

  if (view?.name === 'stepup') {
    const { lock } = view;
    return (
      <ConfirmItsYou
        action="MONEY_LOCK_UNLOCK"
        binding={{ lockId: lock.lockId }}
        onToken={async (token, key) => {
          try {
            const next = await requestUnlock.mutateAsync({ lockId: lock.lockId, stepUpToken: token, idempotencyKey: key });
            setView({ name: 'waiting', lock: next });
          } catch (e) {
            // A refusal about the lock itself ends here with the BFF's own sentence; step-up problems stay on the sheet.
            const wording = bffWording(e);
            if (e instanceof ApiError && e.code?.startsWith('MONEY_LOCK_') && wording) {
              void qc.invalidateQueries({ queryKey: moneyLockKeys.all });
              return setView({ name: 'notice', body: wording });
            }
            throw e;
          }
        }}
        // Cancelling the sheet changes nothing and calls nothing.
        onCancel={() => setView(null)}
      />
    );
  }

  if (view?.name === 'waiting') {
    const { lock } = view;
    const at = lock.unlockAt ? formatInstant(lock.unlockAt) : '';
    return (
      <Outcome
        kicker={t('ml.waiting.kicker')}
        icon="clock"
        title={t('ml.waiting.title', { at })}
        sub={t('ml.waiting.sub')}
        rows={[[t('ml.row.lockedNow'), formatMoney(lock.amount)], [t('ml.row.unlocks'), at]]}
        note={t('ml.waiting.plain')}
        dock={
          <>
            <FailureLine notice={keeping.notice} />
            <button type="button" className="btn primary" onClick={back}>
              {t('common.done')}
            </button>
            <button type="button" className="btn quiet" disabled={cancelUnlock.isPending || keeping.waiting} onClick={() => keepLocked(lock)}>
              {cancelUnlock.isPending ? t('ml.keeping') : t('ml.keep')}
            </button>
          </>
        }
      />
    );
  }

  if (view?.name === 'locked') {
    const { lock } = view;
    return (
      <Outcome
        kicker={t('ml.locked.kicker')}
        amount={lock.amount}
        title={t('ml.locked.title')}
        sub={t('ml.locked.sub')}
        rows={[
          [t('ml.row.account'), label(accountOf(accounts, lock.accountId), lock.accountId)],
          [t('ml.row.locked'), formatMoney(lock.amount)],
          ...(lock.availableBalance ? ([[t('ml.row.available'), formatMoney(lock.availableBalance)]] as const) : []),
        ]}
        dock={
          <button type="button" className="btn primary" onClick={back}>
            {t('common.done')}
          </button>
        }
      />
    );
  }

  const gone = !locks.isPending && !active && view === null ? seenUnlocking.current : null;
  if (gone) return <Unlocked lockId={gone.lockId} accountId={gone.accountId} accounts={accounts} onExit={onExit} />;

  if (view?.name === 'amount') {
    const currency = source?.balance.currency ?? 'SGD';
    const amount = parseAmountInput(text, currency);
    const money: Money | null = amount ? { currency, amountMinor: amount } : null;
    const submit = () => {
      if (!source || !money) return;
      lockKey.current ??= crypto.randomUUID();
      locking.clear();
      lockFunds.mutate(
        { accountId: source.accountId, amount: money, idempotencyKey: lockKey.current },
        {
          onSuccess: (lock) => {
            lockKey.current = null;
            setText('');
            setView({ name: 'locked', lock });
          },
          onError: (e) => {
            // More than is available: the BFF's own sentence goes under the amount, and the customer chooses again.
            if (e instanceof ApiError && e.code === 'MONEY_LOCK_AMOUNT_EXCEEDS_AVAILABLE') {
              lockKey.current = null;
              const wording = bffWording(e);
              if (wording) return locking.fail(e, wording);
            }
            const wording = bffWording(e);
            if (e instanceof ApiError && e.code?.startsWith('MONEY_LOCK_') && wording) return setView({ name: 'notice', body: wording });
            locking.fail(e, wording);
          },
        },
      );
    };
    return (
      <div className="view">
        <AppBar title={t('ml.amount.title')} onBack={back} />
        <div className="content amountwrap mlamount">
          <div className="caps" style={{ marginTop: 4 }}>
            {t('ml.amount.label')}
          </div>
          <AmountPad
            text={text}
            currency={currency}
            onChange={(v) => {
              setText(v);
              locking.fresh();
              lockKey.current = null;
            }}
          />
          {locking.notice ? (
            <FailureHint notice={locking.notice} />
          ) : source && availability.data ? (
            <p className="hint">{t('transfer.availableIn', { amount: formatMoney(availability.data.availableBalance), name: source.name })}</p>
          ) : null}
          {source ? (
            <div className="facts">
              <span>
                {t('ml.from')} <b>{label(source, source.accountId)}</b>
              </span>
            </div>
          ) : null}
        </div>
        <Dock>
          <button type="button" className="btn primary" disabled={!money || lockFunds.isPending || locking.waiting} onClick={submit}>
            {lockFunds.isPending ? (
              t('ml.amount.locking')
            ) : money ? (
              <>
                {t('ml.amount.cta')}{' '}
                <MoneyInline money={money} />
              </>
            ) : (
              t('ml.intro.cta')
            )}
          </button>
        </Dock>
      </div>
    );
  }

  function keepLocked(lock: Lock) {
    keeping.clear();
    const unlock = `${lock.lockId} ${lock.unlockAt ?? ''}`;
    if (unlock !== keepKey.current.unlock) keepKey.current = { unlock, key: crypto.randomUUID() };
    cancelUnlock.mutate(
      { lockId: lock.lockId, idempotencyKey: keepKey.current.key },
      {
        onSuccess: () => setView(null),
        onError: (e) => {
          keeping.fail(e, bffWording(e));
          if (e instanceof ApiError && e.code === 'MONEY_LOCK_STATE_CONFLICT') void locks.refetch();
        },
      },
    );
  }

  if (locks.isPending) {
    return (
      <div className="view">
        <AppBar title={t('ml.title')} onBack={onExit} />
        <div className="content">
          <p className="hint" role="status">
            {t('common.loading')}
          </p>
        </div>
      </div>
    );
  }

  if (locks.isError) {
    return (
      <div className="view">
        <AppBar title={t('ml.title')} onBack={onExit} />
        <div className="content">
          <ErrorBanner>{bffWording(locks.error) ?? t('ml.loadError')}</ErrorBanner>
        </div>
        <Dock>
          <button type="button" className="btn primary" onClick={() => void locks.refetch()}>
            {t('common.retry')}
          </button>
        </Dock>
      </div>
    );
  }

  if (!active) {
    return (
      <div className="view">
        <AppBar title={t('ml.title')} onBack={onExit} />
        <div className="content">
          <Head title={t('ml.intro.head')} sub={t('ml.intro.sub')} />
          <ul className="mlbullets">
            {(['ml.intro.1', 'ml.intro.2', 'ml.intro.3'] as const).map((k) => (
              <li key={k}>
                <Icon name="check" />
                {k === 'ml.intro.3' && waitHours ? t('ml.intro.3.hours', { hours: hoursText(waitHours) }) : t(k)}
              </li>
            ))}
          </ul>
        </div>
        <Dock>
          <button type="button" className="btn primary" disabled={!source} onClick={() => setView({ name: 'amount' })}>
            {t('ml.intro.cta')}
          </button>
        </Dock>
      </div>
    );
  }

  const unlocking = active.status === 'UNLOCKING';
  return (
    <div className="view">
      <AppBar title={t('ml.title')} onBack={onExit} />
      <div className="content">
        <Head title={t('ml.on.head')} sub={t('ml.on.sub', { amount: formatMoney(active.amount) })} />
        <Rows rows={lockRows(active, accountOf(accounts, active.accountId))} />
        <p className="hint mlwait">
          <Icon name="clock" />
          {unlocking && active.unlockAt ? t('ml.on.unlocking', { at: formatInstant(active.unlockAt) }) : waitHours ? t('ml.on.wait.hours', { hours: hoursText(waitHours) }) : t('ml.on.wait')}
        </p>
        <FailureLine notice={keeping.notice} />
      </div>
      <Dock>
        {unlocking ? (
          <button type="button" className="btn outline" disabled={cancelUnlock.isPending || keeping.waiting} onClick={() => keepLocked(active)}>
            {cancelUnlock.isPending ? t('ml.keeping') : t('ml.keep')}
          </button>
        ) : (
          <button type="button" className="btn outline" onClick={() => setView({ name: 'stepup', lock: active })}>
            {t('ml.unlock')}
          </button>
        )}
      </Dock>
    </div>
  );
}
