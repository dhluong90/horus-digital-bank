import type { Again } from '../confirm/again';
import { useEffect, useReducer, useState } from 'react';
import { Dock, ErrorBanner, JRow, JourneyView } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { MoneyDisplay } from '../../components/Money';
import { t } from '../../i18n';
import { ApiError } from '../../api/client';
import { exponentOf, formatMoney, type Money } from '../../money';
import { useCreatePayment, useRefreshBalances } from '../../api/queries';
import { usePaymentOutcome } from '../../api/usePaymentOutcome';
import type { Account, PaymentStatus } from '../../api/types';
import { FailureLine } from '../payacct/FailureLine';
import { useAttempt } from '../payacct/useAttempt';
import { HarbourRefusal } from '../refusal/HarbourRefusal';
import { rejectionOf } from '../refusal/resolve';
import { amountOf, flowReducer, initialFlow, type FlowState } from './flow';

interface Props {
  /** What a payment that was not sent already said: the amount and the account to pay from. */
  again?: Again | null | undefined;
  accounts: ReadonlyArray<Account>;
  onExit: () => void;
  /** Where "Open Money Lock" goes from a refusal about locked money. */
  onOpenMoneyLock?: () => void;
  onOpenLimits?: () => void;
}

/** After this long without a result, the screen says it is taking longer. */
const SLOW_MS = 10_000;

const label = (a: Account) => `${a.name} ••• ${a.maskedNumber}`;

export function TransferFlow({ accounts, again, onExit, onOpenMoneyLock, onOpenLimits }: Props) {
  const [state, dispatch] = useReducer(flowReducer, { accounts, again }, initialFlow);
  const from = accounts.find((a) => a.accountId === state.fromId);
  const to = accounts.find((a) => a.accountId === state.toId);
  const currency = from?.balance.currency ?? 'SGD';
  const amount = amountOf(state, currency);

  if (!from || !to) {
    return (
      <JourneyView title={t('transfer.title')} onBack={onExit}>
        <ErrorBanner>{t('transfer.sameAccount')}</ErrorBanner>
      </JourneyView>
    );
  }

  switch (state.screen) {
    case 'accounts':
      return <AccountsStep from={from} to={to} dispatch={dispatch} onExit={onExit} />;
    case 'pick-from':
    case 'pick-to': {
      const leg = state.screen === 'pick-from' ? 'from' : 'to';
      return (
        <PickStep
          accounts={accounts}
          selectedId={leg === 'from' ? state.fromId : state.toId}
          title={t(leg === 'from' ? 'transfer.from' : 'transfer.to')}
          onBack={() => dispatch({ type: 'goto', screen: 'accounts' })}
          onChoose={(accountId) => dispatch({ type: 'choose', leg, accountId })}
        />
      );
    }
    case 'amount':
      return <AmountStep from={from} to={to} state={state} amount={amount} currency={currency} dispatch={dispatch} />;
    case 'review':
      return <ReviewStep from={from} to={to} state={state} amount={amount} dispatch={dispatch} />;
    case 'sending':
      return state.paymentId && amount ? (
        <SendingStep paymentId={state.paymentId} to={to} amount={amount} from={from} dispatch={dispatch} onExit={onExit} />
      ) : null;
    case 'receipt':
      return null;
    case 'rejected':
      return (
        <HarbourRefusal
          route="transfer"
          paymentId={state.paymentId}
          rejection={state.rejection}
          amount={amount}
          toName={to.name}
          onSend={(text) => dispatch({ type: 'prefill', text })}
          onChange={() => dispatch({ type: 'retry' })}
          onExit={onExit}
          {...(onOpenMoneyLock ? { onOpenMoneyLock } : {})}
          {...(onOpenLimits ? { onOpenLimits } : {})}
        />
      );
  }
}

type Dispatch = React.Dispatch<Parameters<typeof flowReducer>[1]>;

function AccountsStep({ from, to, dispatch, onExit }: { from: Account; to: Account; dispatch: Dispatch; onExit: () => void }) {
  return (
    <JourneyView
      title={t('transfer.title')}
      onBack={onExit}
      after={
        <Dock>
          <button type="button" className="btn primary" onClick={() => dispatch({ type: 'goto', screen: 'amount' })}>
            {t('common.continue')}
          </button>
        </Dock>
      }
    >
      <div className="jrows">
        <div className="acctrow">
          <div className="legrow">
            <div className="caps">{t('transfer.from')}</div>
          </div>
          <AccountButton account={from} onClick={() => dispatch({ type: 'goto', screen: 'pick-from' })} />
        </div>
        <div className="acctrow">
          <div className="legrow">
            <div className="caps">{t('transfer.to')}</div>
            <button type="button" className="swapbtn" onClick={() => dispatch({ type: 'swap' })}>
              <Icon name="updown" />
              {t('transfer.swap')}
            </button>
          </div>
          <AccountButton account={to} onClick={() => dispatch({ type: 'goto', screen: 'pick-to' })} />
        </div>
      </div>
    </JourneyView>
  );
}

function AccountButton({ account, onClick }: { account: Account; onClick: () => void }) {
  return (
    <button type="button" className="acct" onClick={onClick}>
      <span>
        <div className="n">{label(account)}</div>
        <div className="s">{t('transfer.available', { amount: formatMoney(account.availableBalance) })}</div>
      </span>
      <Icon name="chev" />
    </button>
  );
}

function PickStep(props: {
  accounts: ReadonlyArray<Account>;
  selectedId: string;
  title: string;
  onBack: () => void;
  onChoose: (id: string) => void;
}) {
  return (
    <JourneyView title={props.title} onBack={props.onBack}>
      <ul className="jlist" aria-label={t('transfer.choose')}>
        {props.accounts.map((a) => {
          const on = a.accountId === props.selectedId;
          return (
            <li key={a.accountId}>
              <button type="button" className="lrow" aria-pressed={on} onClick={() => props.onChoose(a.accountId)}>
                <span className="tx">
                  <b>{label(a)}</b>
                  <span>{t('transfer.available', { amount: formatMoney(a.availableBalance) })}</span>
                </span>
                <span className={on ? 'radio on' : 'radio'}>{on ? <Icon name="check" /> : null}</span>
              </button>
            </li>
          );
        })}
      </ul>
    </JourneyView>
  );
}

const KEYS = ['1', '2', '3', '4', '5', '6', '7', '8', '9', '.', '0', 'back'] as const;

function AmountStep(props: { from: Account; to: Account; state: FlowState; amount: Money | null; currency: string; dispatch: Dispatch }) {
  const { from, to, state, amount, currency, dispatch } = props;
  const decimals = exponentOf(currency) > 0;
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (/^\d$/.test(e.key) || e.key === '.') dispatch({ type: 'key', key: e.key, currency });
      else if (e.key === 'Backspace') dispatch({ type: 'key', key: 'back', currency });
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [dispatch, currency]);

  const symbol = formatMoney({ currency, amountMinor: 0 }).replace(/[\d.,]/g, '');
  const shown = state.text ? groupTyped(state.text) : '0';
  const long = symbol.length + shown.length > 9;
  return (
    <JourneyView
      title={t('transfer.title')}
      onBack={() => dispatch({ type: 'goto', screen: 'accounts' })}
      sheetClass="amountsheet"
      after={
        <>
          <div className="keypad" role="group" aria-label={t('transfer.amount')}>
            {KEYS.map((k) => (
              <button
                key={k}
                type="button"
                className="key"
                disabled={k === '.' && !decimals}
                aria-label={k === 'back' ? t('common.back') : k === '.' ? t('keypad.point') : k}
                onClick={() => dispatch({ type: 'key', key: k, currency })}
              >
                {k === 'back' ? <Icon name="del" /> : k}
              </button>
            ))}
          </div>
          <Dock>
            <button type="button" className="btn primary" disabled={!amount} onClick={() => dispatch({ type: 'goto', screen: 'review' })}>
              {t('transfer.review')}
            </button>
          </Dock>
        </>
      }
    >
      <dl className="jrows compact">
        <JRow label={t('transfer.from')}>{label(from)}</JRow>
        <JRow label={t('transfer.to')}>{label(to)}</JRow>
      </dl>
      <div className="caps amtlabel">{t('transfer.amount')}</div>
      <div className={long ? 'amount disp long' : 'amount disp'} role="status" aria-label={`${t('transfer.amount')} ${state.text || '0'}`}>
        <small>{symbol}</small>
        {state.text ? <span>{shown}</span> : <span className="zero">0</span>}
        <span className="caret" aria-hidden="true" />
      </div>
      <div className="hint">{t('transfer.availableIn', { amount: formatMoney(from.availableBalance), name: from.name })}</div>
    </JourneyView>
  );
}

/** Thousand separators on the typed text, by string operations only. */
function groupTyped(text: string): string {
  const [whole = '', frac] = text.split('.');
  const grouped = whole.replace(/\B(?=(\d{3})+(?!\d))/g, ',');
  return frac === undefined ? grouped : `${grouped}.${frac}`;
}

function ReviewStep(props: { from: Account; to: Account; state: FlowState; amount: Money | null; dispatch: Dispatch }) {
  const { from, to, state, amount, dispatch } = props;
  const create = useCreatePayment();
  const attempt = useAttempt('payment');
  if (!amount) return null;

  const confirm = () => {
    const idempotencyKey = state.intentKey ?? crypto.randomUUID();
    dispatch({ type: 'intent', key: idempotencyKey });
    attempt.clear();
    create.mutate(
      { idempotencyKey, body: { type: 'OWN_TRANSFER', fromAccountId: from.accountId, toAccountId: to.accountId, amount } },
      {
        onSuccess: (accepted) => dispatch({ type: 'accepted', paymentId: accepted.paymentId }),
        onError: (e) => {
          if (e instanceof ApiError && e.problem.status === 422 && e.code && e.code !== 'IDEMPOTENCY_KEY_REUSE_MISMATCH') {
            dispatch({ type: 'rejected', code: e.code, message: e.problem.detail ?? null });
          } else {
            attempt.fail(e, t('transfer.submitError'));
          }
        },
      },
    );
  };

  return (
    <JourneyView
      title={t('transfer.review')}
      onBack={() => dispatch({ type: 'goto', screen: 'amount' })}
      after={
        <Dock>
          <button type="button" className="btn primary" disabled={create.isPending || attempt.waiting} onClick={confirm}>
            {create.isPending ? (
              <>
                <span className="spin" aria-hidden="true" />
                {t('transfer.working')}
              </>
            ) : (
              // The words above say trying again is safe, so the button does not look like a second transfer.
              attempt.notice?.tone === 'wait' ? t('common.retry') : t('transfer.move', { amount: formatMoney(amount) })
            )}
          </button>
        </Dock>
      }
    >
      <div className="caps">{t('transfer.moving')}</div>
      <MoneyDisplay money={amount} className="big disp" />
      <dl className="jrows">
        <JRow label={t('transfer.from')} sub={t('transfer.fromYour')}>
          {label(from)}
        </JRow>
        <JRow label={t('transfer.to')} sub={t('transfer.toYour')}>
          {label(to)}
        </JRow>
        <JRow label={t('transfer.arrives')}>
          <span className="cap1">{t('transfer.instantly')}</span>
        </JRow>
        <JRow label={t('transfer.fee')}>
          <span className="cap1">{t('transfer.none')}</span>
        </JRow>
      </dl>
      <FailureLine notice={attempt.notice} />
    </JourneyView>
  );
}

function SendingStep(props: { paymentId: string; from: Account; to: Account; amount: Money; dispatch: Dispatch; onExit: () => void }) {
  const { paymentId, from, to, amount, dispatch, onExit } = props;
  const { status, channel } = usePaymentOutcome(paymentId);
  const refresh = useRefreshBalances();
  const [fresh, setFresh] = useState(false);
  const [slow, setSlow] = useState(false);
  const state = status?.status;

  useEffect(() => {
    const id = setTimeout(() => setSlow(true), SLOW_MS);
    return () => clearTimeout(id);
  }, []);

  useEffect(() => {
    const left = new AbortController();
    if (state === 'REJECTED') {
      void rejectionOf(paymentId, status, left.signal).then((r) => {
        if (!left.signal.aborted) dispatch({ type: 'rejected', ...r });
      });
    } else if (state === 'COMPLETED') {
      void refresh().then(() => setFresh(true));
    }
    return () => left.abort();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [state]);

  if (state === 'COMPLETED' && status) {
    return <Receipt status={status} from={from} to={to} amount={amount} fresh={fresh} onDone={onExit} />;
  }

  return (
    <JourneyView variant="sending" sheetClass="sendsheet">
      <div role="status" aria-live="polite">
        <div className="caps accent kicker">{t('transfer.sendingKicker')}</div>
        <h2 className="sendhead">{t('transfer.sending', { amount: formatMoney(amount) })}</h2>
        <p className="sendto">{t('transfer.sendingTo', { name: label(to) })}</p>
        <ol className="steps">
          <li className="done">{t('transfer.step.checked')}</li>
          <li className="here">{t('transfer.step.sent')}</li>
          <li>{t('transfer.step.arrived')}</li>
        </ol>
        <p className="caps live">{t(channel === 'push' ? 'transfer.status.live' : 'transfer.status.polling')}</p>
        {slow ? <p className="slow">{t('transfer.slow')}</p> : null}
      </div>
    </JourneyView>
  );
}

function Receipt(props: { status: PaymentStatus; from: Account; to: Account; amount: Money; fresh: boolean; onDone: () => void }) {
  const { status, from, to, amount, fresh, onDone } = props;
  // After the refresh the balances come from the accounts the host reports, never from local arithmetic.
  const time = status.completedAt ? new Intl.DateTimeFormat('en-SG', { hour: 'numeric', minute: '2-digit' }).format(new Date(status.completedAt)) : null;
  return (
    <JourneyView
      variant="receipt"
      sheetClass="rcptsheet"
      mark={<Icon name="check" />}
      after={
        <Dock>
          <button type="button" className="btn primary" onClick={onDone}>
            {t('receipt.done')}
          </button>
        </Dock>
      }
    >
      <div className="rcpthead">
        <div className="caps accent kicker">{t('receipt.moved')}</div>
        <MoneyDisplay money={amount} className="big disp" />
        <div className="sendto">
          {t('receipt.to')} <b>{label(to)}</b>
        </div>
      </div>
      <dl className="jrows">
        {time ? <JRow label={t('receipt.time')}>{time}</JRow> : null}
        <JRow label={t('receipt.from')}>{label(from)}</JRow>
        <JRow label={t('receipt.toRow')}>{label(to)}</JRow>
        {status.reference ? <JRow label={t('receipt.reference')}>{status.reference}</JRow> : null}
        {fresh ? <JRow label={t('receipt.now', { name: from.name })}>{formatMoney(from.balance)}</JRow> : null}
        {fresh ? <JRow label={t('receipt.now', { name: to.name })}>{formatMoney(to.balance)}</JRow> : null}
      </dl>
    </JourneyView>
  );
}
