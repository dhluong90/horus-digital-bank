import { useEffect, useReducer, useState } from 'react';
import { AppBar, Dock, ErrorBanner } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { MoneyDisplay } from '../../components/Money';
import { t } from '../../i18n';
import { exponentOf, formatMoney, type Money } from '../../money';
import { useCreatePayment, useRefreshBalances } from '../../api/queries';
import { usePaymentOutcome } from '../../api/usePaymentOutcome';
import type { Account, PaymentStatus } from '../../api/types';
import { amountOf, flowReducer, initialFlow, type FlowState } from './flow';

interface Props {
  accounts: ReadonlyArray<Account>;
  onExit: () => void;
}

const label = (a: Account) => `${a.name} ••• ${a.maskedNumber}`;

export function TransferFlow({ accounts, onExit }: Props) {
  const [state, dispatch] = useReducer(flowReducer, accounts, initialFlow);
  const from = accounts.find((a) => a.accountId === state.fromId);
  const to = accounts.find((a) => a.accountId === state.toId);
  const currency = from?.balance.currency ?? 'SGD';
  const amount = amountOf(state, currency);

  if (!from || !to) {
    return (
      <div className="view">
        <AppBar title={t('transfer.title')} onBack={onExit} />
        <div className="content">
          <ErrorBanner>{t('transfer.sameAccount')}</ErrorBanner>
        </div>
      </div>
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
      return <RejectedStep rejection={state.rejection} amount={amount} onChange={() => dispatch({ type: 'retry' })} onExit={onExit} />;
  }
}

type Dispatch = React.Dispatch<Parameters<typeof flowReducer>[1]>;

function AccountsStep({ from, to, dispatch, onExit }: { from: Account; to: Account; dispatch: Dispatch; onExit: () => void }) {
  return (
    <div className="view">
      <AppBar title={t('transfer.title')} onBack={onExit} />
      <div className="content">
        <div className="route">
          <div className="leg done">
            <div className="stop" />
            <div className="caps">{t('transfer.from')}</div>
            <AccountButton account={from} onClick={() => dispatch({ type: 'goto', screen: 'pick-from' })} />
          </div>
          <div className="leg here">
            <div className="stop" />
            <div className="legrow">
              <div className="caps">{t('transfer.to')}</div>
              <button type="button" className="swapbtn" onClick={() => dispatch({ type: 'swap' })}>
                <Icon name="updown" />
                {t('transfer.swap')}
              </button>
            </div>
            <AccountButton account={to} onClick={() => dispatch({ type: 'goto', screen: 'pick-to' })} />
          </div>
          <div className="leg end todo">
            <div className="stop" />
            <div className="caps">{t('transfer.amount')}</div>
            <div className="s">{t('transfer.next')}</div>
          </div>
        </div>
      </div>
      <Dock>
        <button type="button" className="btn primary" onClick={() => dispatch({ type: 'goto', screen: 'amount' })}>
          {t('common.continue')}
        </button>
      </Dock>
    </div>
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
    <div className="view">
      <AppBar title={props.title} onBack={props.onBack} />
      <div className="content">
        <ul className="panelcard" aria-label={t('transfer.choose')}>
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
      </div>
    </div>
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
  return (
    <div className="view">
      <AppBar title={t('transfer.title')} onBack={() => dispatch({ type: 'goto', screen: 'accounts' })} />
      <div className="content">
        <div className="route">
          <div className="leg done">
            <div className="stop" />
            <div className="caps">{t('transfer.from')}</div>
            <div className="v">{label(from)}</div>
          </div>
          <div className="leg done">
            <div className="stop" />
            <div className="caps">{t('transfer.to')}</div>
            <div className="v">{label(to)}</div>
          </div>
          <div className="leg here end">
            <div className="stop" />
            <div className="caps">{t('transfer.amount')}</div>
            <div className="amount disp" role="status" aria-label={`${t('transfer.amount')} ${state.text || '0'}`}>
              <small>{symbol}</small>
              {state.text ? <span>{groupTyped(state.text)}</span> : <span className="zero">0</span>}
              <span className="caret" aria-hidden="true" />
            </div>
            <div className="hint">{t('transfer.availableIn', { amount: formatMoney(from.availableBalance), name: from.name })}</div>
          </div>
        </div>
      </div>
      <div className="keypad" role="group" aria-label={t('transfer.amount')} style={{ padding: '0 20px' }}>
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
    </div>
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
  const [failed, setFailed] = useState(false);
  if (!amount) return null;

  const confirm = () => {
    const idempotencyKey = state.intentKey ?? crypto.randomUUID();
    dispatch({ type: 'intent', key: idempotencyKey });
    setFailed(false);
    create.mutate(
      { idempotencyKey, body: { type: 'OWN_TRANSFER', fromAccountId: from.accountId, toAccountId: to.accountId, amount } },
      {
        onSuccess: (accepted) => dispatch({ type: 'accepted', paymentId: accepted.paymentId }),
        onError: (e) => {
          if (e.problem.status === 422 && e.code && e.code !== 'IDEMPOTENCY_KEY_REUSE_MISMATCH') {
            dispatch({ type: 'rejected', code: e.code, message: e.problem.detail ?? null });
          } else {
            setFailed(true);
          }
        },
      },
    );
  };

  return (
    <div className="view">
      <AppBar title={t('transfer.review')} onBack={() => dispatch({ type: 'goto', screen: 'amount' })} />
      <div className="content">
        <div className="caps">{t('transfer.moving')}</div>
        <MoneyDisplay money={amount} className="big disp" />
        <div className="route" style={{ marginTop: 20 }}>
          <div className="leg done">
            <div className="stop" />
            <div className="v">{label(from)}</div>
            <div className="s">{t('transfer.fromYour')}</div>
          </div>
          <div className="leg end">
            <div className="stop" />
            <div className="v">{label(to)}</div>
            <div className="s">{t('transfer.toYour')}</div>
          </div>
        </div>
        <div className="facts">
          <span>
            {t('transfer.arrives')} <b>{t('transfer.instantly')}</b>
          </span>
          <span>
            {t('transfer.fee')} <b>{t('transfer.none')}</b>
          </span>
        </div>
        {failed ? <ErrorBanner>{t('transfer.submitError')}</ErrorBanner> : null}
      </div>
      <Dock>
        <button type="button" className="btn primary" disabled={create.isPending} onClick={confirm}>
          {create.isPending ? t('transfer.working') : t('transfer.move', { amount: formatMoney(amount) })}
        </button>
      </Dock>
    </div>
  );
}

function SendingStep(props: { paymentId: string; from: Account; to: Account; amount: Money; dispatch: Dispatch; onExit: () => void }) {
  const { paymentId, from, to, amount, dispatch, onExit } = props;
  const { status, channel } = usePaymentOutcome(paymentId);
  const refresh = useRefreshBalances();
  const [fresh, setFresh] = useState(false);
  const state = status?.status;

  useEffect(() => {
    if (state === 'REJECTED') {
      dispatch({ type: 'rejected', code: status?.reasonCode ?? null, message: status?.reasonMessage ?? null });
    } else if (state === 'COMPLETED') {
      void refresh().then(() => setFresh(true));
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [state]);

  if (state === 'COMPLETED' && status) {
    return <Receipt status={status} from={from} to={to} amount={amount} fresh={fresh} onDone={onExit} />;
  }

  return (
    <div className="view">
      <div className="proc" role="status" aria-live="polite">
        <div className="caps accent">{t('transfer.sendingKicker')}</div>
        <h2>{t('transfer.sending', { amount: formatMoney(amount) })}</h2>
        <p>{t('transfer.sendingTo', { name: label(to) })}</p>
        <div className="route">
          <div className="leg done">
            <div className="stop" />
            <div className="v">{t('transfer.step.checked')}</div>
          </div>
          <div className="leg here live">
            <div className="stop" />
            <div className="v">{t('transfer.step.sent')}</div>
          </div>
          <div className="leg end todo">
            <div className="stop" />
            <div className="v">{t('transfer.step.arrived')}</div>
          </div>
        </div>
        <p className="small muted">{t(channel === 'push' ? 'transfer.status.live' : 'transfer.status.polling')}</p>
      </div>
    </div>
  );
}

function Receipt(props: { status: PaymentStatus; from: Account; to: Account; amount: Money; fresh: boolean; onDone: () => void }) {
  const { status, from, to, amount, fresh, onDone } = props;
  // After the refresh the balances come from the accounts the host reports, never from local arithmetic.
  const time = status.completedAt ? new Intl.DateTimeFormat('en-SG', { hour: 'numeric', minute: '2-digit' }).format(new Date(status.completedAt)) : null;
  return (
    <div className="view">
      <div className="content">
        <div className="oc">
          <div className="terminus">
            <Icon name="check" />
          </div>
          <div className="caps accent">{t('receipt.moved')}</div>
          <MoneyDisplay money={amount} className="amt disp" />
          <div className="to">
            {t('receipt.to')} <b>{label(to)}</b>
          </div>
        </div>
        <dl className="panelcard oc-body" style={{ padding: '4px 16px' }}>
          {time ? <Row k={t('receipt.time')} v={time} /> : null}
          <Row k={t('receipt.from')} v={label(from)} />
          <Row k={t('receipt.toRow')} v={label(to)} />
          {fresh ? <Row k={t('receipt.now', { name: from.name })} v={formatMoney(from.balance)} /> : null}
          {fresh ? <Row k={t('receipt.now', { name: to.name })} v={formatMoney(to.balance)} /> : null}
          {status.reference ? <Row k={t('receipt.reference')} v={status.reference} /> : null}
        </dl>
      </div>
      <Dock>
        <button type="button" className="btn primary" onClick={onDone}>
          {t('receipt.done')}
        </button>
      </Dock>
    </div>
  );
}

function Row({ k, v }: { k: string; v: string }) {
  return (
    <div className="kv">
      <dt>{k}</dt>
      <dd>{v}</dd>
    </div>
  );
}

const KNOWN_REJECTIONS = ['LIMIT_EXCEEDED', 'INSUFFICIENT_FUNDS', 'PAYMENT_BLOCKED'] as const;
type KnownRejection = (typeof KNOWN_REJECTIONS)[number];
const isKnown = (code: string | null): code is KnownRejection => KNOWN_REJECTIONS.some((c) => c === code);

function RejectedStep(props: { rejection: FlowState['rejection']; amount: Money | null; onChange: () => void; onExit: () => void }) {
  const code = props.rejection?.code ?? null;
  const serverMessage = props.rejection?.message ?? null;
  const known = isKnown(code) ? code : null;
  const title = t(known ? (`reject.${known}.title` as const) : 'reject.default.title');
  const fallback = t(known ? (`reject.${known}.body` as const) : 'reject.default.body');
  return (
    <div className="view">
      <div className="content">
        <div className="oc" role="alert">
          <div className="terminus err">
            <Icon name="x" />
          </div>
          <div className="caps error">{t('reject.kicker')}</div>
          <h2>{title}</h2>
          <p>{serverMessage ?? fallback}</p>
          {serverMessage ? <p>{t('reject.safe')}</p> : null}
        </div>
        {props.amount ? (
          <dl className="panelcard oc-body">
            <Row k={t('transfer.amount')} v={formatMoney(props.amount)} />
          </dl>
        ) : null}
      </div>
      <Dock>
        <button type="button" className="btn primary" onClick={props.onChange}>
          {t('reject.change')}
        </button>
        <button type="button" className="btn quiet" onClick={props.onExit}>
          {t('reject.close')}
        </button>
      </Dock>
    </div>
  );
}
