import { useEffect, useState } from 'react';
import { useCooldown } from '../../components/useCooldown';
import { fetchHolderName, useBanks } from '../../api/payeesApi';
import { useCreatePayment, useRefreshBalances } from '../../api/queries';
import { usePaymentOutcome } from '../../api/usePaymentOutcome';
import { duplicateOf, holdOf } from '../../api/types';
import { DuplicateWarning } from '../duplicate/DuplicateWarning';
import { HoldView } from '../hold/HoldView';
import type { Account, Participant, Payee } from '../../api/types';
import { AmountFigure, AmountKeys } from '../../components/AmountPad';
import { AppBar, Dock, ErrorBanner, JRow, JourneyView } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { MoneyDisplay } from '../../components/Money';
import { NoticeView } from '../../components/NoticeView';
import { SourcePicker, SourceRow } from '../../components/SourcePicker';
import { OWN_BANK_CODE } from '../../config';
import { t, type MessageKey } from '../../i18n';
import { formatMoney, parseAmountInput } from '../../money';
import { ConfirmItsYou, deliverToPayment } from '../stepup/ConfirmItsYou';
import { noticeFor, type Notice } from './problems';
import { CoolingOff, COOLING_OFF_ACTIVE } from './CoolingOff';
import { Row, Sent, type Rows, type SavePayee } from './Sent';

type Step = 'to' | 'banks' | 'source' | 'name' | 'amount' | 'review' | 'stepup' | 'sending' | 'rejected';

interface Props {
  accounts: ReadonlyArray<Account>;
  /** Paying a saved payee skips the bank, account and name steps. */
  payee?: Payee | null;
  onExit: () => void;
}

export const REJECTIONS = ['HUB_REJECTED', 'NAME_MISMATCH', 'STEP_UP_EXPIRED', 'STEP_UP_ATTEMPTS_EXCEEDED', 'NEW_PAYEE_CAP_EXCEEDED', 'INSUFFICIENT_FUNDS', 'LIMIT_EXCEEDED', 'PAYMENT_BLOCKED', 'HOLD_CANCELLED', 'DUPLICATE_DECLINED', 'DUPLICATE_NOT_CONFIRMED'];

export function PayAccount({ accounts, payee, onExit }: Props) {
  const banks = useBanks();
  const [fromId, setFromId] = useState<string | null>(null);
  const from = accounts.find((a) => a.accountId === fromId) ?? accounts[0];
  const currency = from?.balance.currency ?? 'SGD';
  const [step, setStep] = useState<Step>(payee ? 'amount' : 'to');
  const [bank, setBank] = useState<Participant | null>(null);
  const [number, setNumber] = useState('');
  const [name, setName] = useState(payee?.name ?? '');
  const [nameFromBank, setNameFromBank] = useState(false);
  const [text, setText] = useState('');
  const [intentKey, setIntentKey] = useState<string | null>(null);
  const [paymentId, setPaymentId] = useState<string | null>(null);
  const [rejection, setRejection] = useState<{ code: string | null; message: string | null } | null>(null);

  const payeeBank = payee?.bankCode ? banks.data?.find((b) => b.bankCode === payee.bankCode) : undefined;
  const bankName = payee ? (payeeBank?.bankName ?? payee.bankCode ?? '') : (bank?.bankName ?? '');
  const accountNumber = payee ? (payee.accountId ?? '') : number.trim();
  const minor = parseAmountInput(text, currency);
  const amount = minor === null ? null : { currency, amountMinor: minor };

  const restart = () => {
    setText('');
    setIntentKey(null);
    setPaymentId(null);
    setRejection(null);
    setStep(payee ? 'amount' : 'to');
  };

  if (!from) return null;

  switch (step) {
    case 'to':
      return (
        <ToStep
          bank={bank}
          number={number}
          onNumber={(v) => {
            setNumber(v);
            setIntentKey(null);
          }}
          onPickBank={() => setStep('banks')}
          banksLoading={banks.isPending}
          onBack={onExit}
          onNext={(holder) => {
            setName(holder ?? '');
            setNameFromBank(holder !== null);
            setStep('name');
          }}
        />
      );
    case 'banks':
      return (
        <BankList
          banks={banks.data ?? []}
          selected={bank?.bankCode ?? null}
          loading={banks.isPending}
          failed={banks.isError}
          onRetry={() => void banks.refetch()}
          onBack={() => setStep('to')}
          onChoose={(b) => {
            setBank(b);
            setIntentKey(null);
            setStep('to');
          }}
        />
      );
    case 'name':
      return (
        <NameStep
          bankName={bankName}
          number={number}
          name={name}
          fromBank={nameFromBank}
          onName={(v) => {
            setName(v);
            setIntentKey(null);
          }}
          onBack={() => setStep('to')}
          onNext={() => setStep('amount')}
        />
      );
    case 'amount':
      return (
        <PayAmount
          name={name}
          sub={`${bankName} ••• ${accountNumber.slice(-4)}`}
          from={from}
          text={text}
          currency={currency}
          canReview={!!amount}
          onText={(v) => {
            setText(v);
            setIntentKey(null);
          }}
          onBack={payee ? onExit : () => setStep('name')}
          onReview={() => setStep('review')}
        />
      );
    case 'source':
      return <SourcePicker accounts={accounts} selected={from.accountId} onBack={() => setStep('review')} onChoose={(a) => { setFromId(a.accountId); setIntentKey(null); setStep('review'); }} />;
    case 'review':
      return amount ? (
        <ReviewStep
          many={accounts.length > 1}
          onPickSource={() => setStep('source')}
          from={from}
          name={name}
          bankName={bankName}
          accountNumber={accountNumber}
          bankCode={payee?.bankCode ?? bank?.bankCode ?? ''}
          payee={payee ?? null}
          amount={amount}
          intentKey={intentKey}
          onKey={setIntentKey}
          onBack={() => setStep('amount')}
          onAccepted={(id, needsStepUp) => {
            setPaymentId(id);
            setStep(needsStepUp ? 'stepup' : 'sending');
          }}
        />
      ) : null;
    case 'stepup':
      return paymentId && amount ? (
        <ConfirmItsYou
          action="PAYMENT_ORDER_SIGN"
          binding={{ paymentId }}
          onToken={async (token) => {
            await deliverToPayment(paymentId, token);
            setStep('sending');
          }}
          onCancel={onExit}
        />
      ) : null;
    case 'sending':
      return paymentId && amount ? (
        <Sending
          paymentId={paymentId}
          amount={amount}
          name={name}
          rows={[
            [t('acct.rowBank'), bankName],
            [t('acct.rowAccount'), maskAccount(accountNumber)],
            [t('acct.rowFrom'), `${from.name} ••• ${from.maskedNumber}`],
          ]}
          savePayee={payee ? undefined : { label: name, input: { name: name.trim(), accountNumber: accountNumber, bankCode: bank?.bankCode ?? '' }, binding: { payeeType: 'ACCOUNT', payeeRef: `${bank?.bankCode ?? ''}:${accountNumber}` } }}
          onReject={(code, message) => {
            setRejection({ code, message });
            setStep('rejected');
          }}
          onExit={onExit}
        />
      ) : null;
    case 'rejected': {
      if (rejection?.code === COOLING_OFF_ACTIVE && paymentId) return <CoolingOff paymentId={paymentId} onDone={onExit} />;
      const code = rejection?.code && REJECTIONS.includes(rejection.code) ? rejection.code : null;
      const title = code ? t(`reject.${code}.title` as MessageKey) : t('reject.default.title');
      const body = code ? t(`reject.${code}.body` as MessageKey) : t('reject.default.body');
      return (
        <NoticeView
          title={title}
          body={body}
          detail={code === 'NAME_MISMATCH' ? t('reject.NAME_MISMATCH.entered', { name }) : undefined}
          icon={code === 'DUPLICATE_DECLINED' || code === 'DUPLICATE_NOT_CONFIRMED' ? 'info' : undefined}
          tone={code === 'HUB_REJECTED' || code === 'NAME_MISMATCH' || code === 'NEW_PAYEE_CAP_EXCEEDED' ? 'error' : 'wait'}
          primary={code === 'DUPLICATE_DECLINED' ? { label: t('common.done'), onClick: onExit } : { label: t(code === 'HOLD_CANCELLED' ? 'reject.holdAgain' : 'reject.again'), onClick: restart }}
          {...(code === 'HOLD_CANCELLED' || code === 'DUPLICATE_DECLINED' ? {} : { secondary: { label: t('reject.close'), onClick: onExit } })}
        />
      );
    }
  }
}

/** How much: the payee on the sheet, the figure, and the keypad pinned above the dock (the frame of the transfer amount). */
export function PayAmount(props: {
  name: string;
  sub: string;
  from: Account;
  text: string;
  currency: string;
  canReview: boolean;
  onText: (next: string) => void;
  onBack: () => void;
  onReview: () => void;
}) {
  const { from } = props;
  return (
    <JourneyView
      title={t('acct.amount')}
      onBack={props.onBack}
      sheetClass="amountsheet"
      after={
        <>
          <AmountKeys text={props.text} currency={props.currency} onChange={props.onText} />
          <Dock>
            <button type="button" className="btn primary" disabled={!props.canReview} onClick={props.onReview}>
              {t('acct.review')}
            </button>
          </Dock>
        </>
      }
    >
      <dl className="jrows compact">
        <JRow label={t('acct.rowTo')} sub={props.sub}>
          {props.name}
        </JRow>
      </dl>
      <div className="caps amtlabel">{t('transfer.amount')}</div>
      <AmountFigure text={props.text} currency={props.currency} />
      <div className="hint">{t('transfer.availableIn', { amount: formatMoney(from.availableBalance), name: from.name })}</div>
    </JourneyView>
  );
}

/** The length check runs first, so the server-supplied pattern only ever sees a short string. */
function formatOk(bank: Participant, number: string): boolean {
  const n = number.trim();
  if (n.length < bank.minLength || n.length > bank.maxLength) return false;
  try {
    return new RegExp(bank.accountFormatRegex).test(n);
  } catch {
    return true;
  }
}

/** Only the last four characters of an account number are shown on review and result screens. */
export const maskAccount = (n: string) => `••• ${n.slice(-4)}`;

function ToStep(props: {
  bank: Participant | null;
  number: string;
  banksLoading: boolean;
  onNumber: (v: string) => void;
  onPickBank: () => void;
  onBack: () => void;
  onNext: (holderName: string | null) => void;
}) {
  const { bank, number } = props;
  const [checking, setChecking] = useState(false);
  const [notice, setNotice] = useState<Notice | null>(null);
  const [touched, setTouched] = useState(false);
  const own = bank?.bankCode === OWN_BANK_CODE;
  const valid = !!bank && formatOk(bank, number);

  const next = () => {
    if (!bank || !valid) {
      setTouched(true);
      return;
    }
    if (!own) return props.onNext(null);
    setChecking(true);
    setNotice(null);
    fetchHolderName(number.trim()).then(
      (holder) => {
        setChecking(false);
        props.onNext(holder);
      },
      (e: unknown) => {
        setChecking(false);
        setNotice(noticeFor(e));
      },
    );
  };

  if (notice) {
    return (
      <NoticeView
        title={notice.title}
        body={notice.body}
        tone={notice.tone}
        primary={{ label: notice.tone === 'error' ? t('acct.changeNumber') : t('common.retry'), onClick: () => (notice.tone === 'error' ? setNotice(null) : next()) }}
        secondary={{ label: t('common.back'), onClick: () => setNotice(null) }}
      />
    );
  }

  return (
    <div className="view">
      <AppBar title={t('acct.title')} onBack={props.onBack} />
      <div className="content">
        <div className="caps fieldlbl">{t('acct.bank')}</div>
        <button type="button" className="acct bankbtn" onClick={props.onPickBank}>
          <span>
            <div className="n">{bank ? bank.bankName : t('acct.chooseBank')}</div>
          </span>
          <Icon name="chev" />
        </button>
        <label className="caps fieldlbl" htmlFor="acct-number">
          {t('acct.number')}
        </label>
        <div className={touched && !valid && bank ? 'field error' : 'field'}>
          <input
            id="acct-number"
            inputMode="numeric"
            autoComplete="off"
            value={number}
            placeholder={bank ? t('acct.numberPh', { min: String(bank.minLength), max: String(bank.maxLength) }) : t('acct.numberPhNoBank')}
            onChange={(e) => props.onNumber(e.target.value)}
            onBlur={() => setTouched(true)}
          />
        </div>
        {touched && bank && !valid ? <p className="hint error">{t('acct.numberBad', { min: String(bank.minLength), max: String(bank.maxLength) })}</p> : null}
      </div>
      <Dock>
        <button type="button" className="btn primary" disabled={checking || !bank || number.trim() === ''} onClick={next}>
          {checking ? t('acct.checking') : t('common.continue')}
        </button>
      </Dock>
    </div>
  );
}

function BankList(props: {
  banks: Participant[];
  selected: string | null;
  loading: boolean;
  failed: boolean;
  onRetry: () => void;
  onBack: () => void;
  onChoose: (b: Participant) => void;
}) {
  return (
    <div className="view">
      <AppBar title={t('acct.chooseBank')} onBack={props.onBack} />
      <div className="content listpad">
        {props.failed ? (
          <>
            <ErrorBanner>{t('err.unavailable.body')}</ErrorBanner>
            <button type="button" className="btn quiet" onClick={props.onRetry}>
              {t('common.retry')}
            </button>
          </>
        ) : props.loading ? (
          <div className="skeleton skelrow" aria-label={t('common.loading')} />
        ) : (
          <ul className="panelcard" aria-label={t('acct.chooseBank')}>
            {props.banks.map((b) => {
              const on = b.bankCode === props.selected;
              return (
                <li key={b.bankCode}>
                  <button type="button" className="lrow" aria-pressed={on} onClick={() => props.onChoose(b)}>
                    <span className="tx">
                      <b>{b.bankName}</b>
                    </span>
                    <span className={on ? 'radio on' : 'radio'}>{on ? <Icon name="check" /> : null}</span>
                  </button>
                </li>
              );
            })}
          </ul>
        )}
      </div>
    </div>
  );
}

function NameStep(props: { bankName: string; number: string; name: string; fromBank: boolean; onName: (v: string) => void; onBack: () => void; onNext: () => void }) {
  const { fromBank, name } = props;
  return (
    <div className="view">
      <AppBar title={t('acct.title')} onBack={props.onBack} />
      <div className="content">
        <div className="caps accent fieldlbl">{fromBank ? t('acct.nameOwn', { bank: props.bankName }) : t('acct.nameTyped')}</div>
        {fromBank ? (
          <div className="who">
            <div className="n" data-testid="holder-name">
              {name}
            </div>
            <div className="s">
              {props.bankName} ••• {props.number.trim().slice(-4)}
            </div>
          </div>
        ) : (
          <>
            <label className="sr-only" htmlFor="acct-name">
              {t('acct.nameTyped')}
            </label>
            <div className="field">
              <input id="acct-name" autoComplete="off" maxLength={140} placeholder={t('acct.namePh')} value={name} onChange={(e) => props.onName(e.target.value)} />
            </div>
            <p className="hint">{t('acct.nameHint')}</p>
          </>
        )}
      </div>
      <Dock>
        <button type="button" className="btn primary" disabled={name.trim() === ''} onClick={props.onNext}>
          {fromBank ? t('acct.confirmName') : t('common.continue')}
        </button>
      </Dock>
    </div>
  );
}

function ReviewStep(props: {
  from: Account;
  name: string;
  bankName: string;
  accountNumber: string;
  bankCode: string;
  payee: Payee | null;
  amount: { currency: string; amountMinor: number };
  intentKey: string | null;
  many: boolean;
  onPickSource: () => void;
  onKey: (k: string) => void;
  onBack: () => void;
  onAccepted: (paymentId: string, needsStepUp: boolean) => void;
}) {
  const { from, payee, amount } = props;
  const create = useCreatePayment();
  const [notice, setNotice] = useState<Notice | null>(null);
  const cooldown = useCooldown();

  const send = () => {
    const key = props.intentKey ?? crypto.randomUUID();
    props.onKey(key);
    setNotice(null);
    create.mutate(
      {
        idempotencyKey: key,
        body: {
          type: 'SG_FAST_ACCOUNT',
          fromAccountId: from.accountId,
          creditorAccount: { accountNumber: props.accountNumber, bankCode: props.bankCode, name: props.name.trim() },
          amount,
          ...(payee ? { payeeId: payee.payeeId } : {}),
        },
      },
      {
        onSuccess: (a) => props.onAccepted(a.paymentId, payee?.newPayee === true),
        onError: (e) => {
          const n = noticeFor(e);
          setNotice(n);
          if (n.retryAfterSeconds) cooldown.start(n.retryAfterSeconds);
        },
      },
    );
  };

  return (
    <JourneyView
      title={t('acct.review')}
      onBack={props.onBack}
      after={
        <Dock>
          <button type="button" className="btn primary" disabled={create.isPending || cooldown.active} onClick={send}>
            {create.isPending ? t('transfer.working') : t('acct.send', { amount: formatMoney(amount) })}
          </button>
        </Dock>
      }
    >
      <div className="caps">{t('acct.paying')}</div>
      <MoneyDisplay money={amount} className="big disp" />
      <dl className="jrows">
        <Row k={t('acct.rowTo')} v={props.name} />
        <Row k={t('acct.rowBank')} v={props.bankName} />
        <Row k={t('acct.rowAccount')} v={maskAccount(props.accountNumber)} />
        <SourceRow account={from} many={props.many} onPick={props.onPickSource} />
        <Row k={t('acct.arrives')} v={t('acct.instantly')} />
      </dl>
      {payee?.newPayee ? <p className="hint">{t('acct.newPayee')}</p> : null}
      {notice ? <ErrorBanner>{notice.title}. {notice.body}</ErrorBanner> : null}
    </JourneyView>
  );
}

export function Sending(props: {
  paymentId: string;
  amount: { currency: string; amountMinor: number };
  name: string;
  /** What the result lists under the amount: where it went and where it came from. */
  rows: Rows;
  savePayee?: SavePayee | undefined;
  /** Words for a payment that is not an account payment, for example a bill. */
  copy?: { sending: string; sent: string } | undefined;
  onReject: (code: string | null, message: string | null) => void;
  onExit: () => void;
}) {
  const { paymentId, amount, name } = props;
  const { status, channel } = usePaymentOutcome(paymentId);
  const refresh = useRefreshBalances();
  const [confirmed, setConfirmed] = useState(false);
  const [dupAnswered, setDupAnswered] = useState(false);
  const state: string | undefined = status?.status;
  // What the approval covers: the payee's account line, never the "From" line.
  const signAccount = props.rows.filter(([k]) => k !== t('acct.rowFrom')).at(-1)?.[1];

  useEffect(() => {
    if (state === 'REJECTED') props.onReject(status?.reasonCode ?? null, status?.reasonMessage ?? null);
    else if (state === 'COMPLETED') void refresh();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [state]);

  // The server moves the payment to PENDING_AUTH when it needs the customer's confirmation.
  if (state === 'PENDING_AUTH' && !confirmed) {
    return (
      <ConfirmItsYou
        action="PAYMENT_ORDER_SIGN"
        binding={{ paymentId }}
        {...(status?.authentication?.kind === 'SIGNING' ? { signing: { amount: status.amount, to: name, ...(signAccount ? { account: signAccount } : {}) } } : {})}
        onToken={async (token) => {
          await deliverToPayment(paymentId, token);
          setConfirmed(true);
        }}
        onCancel={props.onExit}
      />
    );
  }

  // Held for a call-back: the status stays PENDING and carries the hold. Any other shape is shown as still sending.
  const hold = state === 'PENDING' ? holdOf(status) : null;
  if (hold) return <HoldView hold={hold} onDone={props.onExit} />;

  // The repeat warning: the payment stays PENDING until the customer answers once.
  const earlier = state === 'PENDING' && !dupAnswered ? duplicateOf(status) : null;
  if (earlier) return <DuplicateWarning paymentId={paymentId} earlier={earlier} amount={amount} name={name} onAnswered={() => setDupAnswered(true)} />;

  if (state === 'COMPLETED') {
    return (
      <Sent
        amount={amount}
        name={name}
        completedAt={status?.completedAt}
        hubReference={status?.hubReference}
        save={props.savePayee}
        copy={props.copy ? { sent: props.copy.sent } : undefined}
        rows={props.rows}
        onDone={props.onExit}
      />
    );
  }

  return (
    <JourneyView variant="sending" sheetClass="sendsheet">
      <div role="status" aria-live="polite">
        <div className="caps accent kicker">{t('transfer.sendingKicker')}</div>
        <h2 className="sendhead">{props.copy?.sending ?? t('transfer.sending', { amount: formatMoney(amount) })}</h2>
        <p className="sendto">{t('acct.sendingTo', { name })}</p>
        <ol className="steps">
          <li className="done">{t('transfer.step.checked')}</li>
          <li className="here">{t('transfer.step.sent')}</li>
          <li>{t('transfer.step.arrived')}</li>
        </ol>
        <p className="caps live">{t(channel === 'push' ? 'transfer.status.live' : 'transfer.status.polling')}</p>
      </div>
    </JourneyView>
  );
}

