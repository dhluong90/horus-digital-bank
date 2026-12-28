import type { Again } from '../confirm/again';
import { useEffect, useRef, useState } from 'react';
import { ApiError } from '../../api/client';
import { createLookup, PROXY_METHODS, QR_METHOD, type ConfiguredType, type ProxyMethod } from '../../api/proxyApi';
import { useCreatePayment } from '../../api/queries';
import type { Account, Payee, ProxyLookup } from '../../api/types';
import { AppBar, Dock, JourneyView } from '../../components/Chrome';
import { MoneyDisplay } from '../../components/Money';
import { NoticeView } from '../../components/NoticeView';
import { SourcePicker, SourceRow } from '../../components/SourcePicker';
import { t } from '../../i18n';
import { formatMoney, parseAmountInput, toAmountInput } from '../../money';
import { PayAmount, Sending } from '../payacct/PayAccount';
import { HarbourRefusal } from '../refusal/HarbourRefusal';
import type { Rejection } from '../refusal/refusal';
import { FailureLine } from '../payacct/FailureLine';
import { useAttempt } from '../payacct/useAttempt';
import { useSource } from '../payacct/useSource';
import { Row, type SavePayee } from '../payacct/Sent';
import { ProxyEntry, proxyValueOf, type ProxyDraft } from './ProxyEntry';
import { QrEntry } from './QrEntry';

type Step = 'to' | 'name' | 'amount' | 'source' | 'review' | 'sending' | 'rejected';
export type Mode = 'proxy' | 'qr';

interface Props {
  /** What a payment that was not sent already said: the amount and the account to pay from. */
  again?: Again | null | undefined;
  mode: Mode;
  /** A type the bank added by configuration that is paid like PayNow: its name titles the screens, its type is sent and only its
   *  kinds of proxy are offered (#682). */
  paymentType?: ConfiguredType | null | undefined;
  accounts: ReadonlyArray<Account>;
  /** A saved PayNow payee: the name check runs at once. */
  payee?: Payee | null | undefined;
  onExit: () => void;
  /** Where "Open Money Lock" goes from a refusal about locked money. */
  onOpenMoneyLock?: (() => void) | undefined;
  onOpenLimits?: (() => void) | undefined;
}

const PROXY_TYPE: Record<ProxyMethod, 'MOBILE' | 'NRIC' | 'UEN'> = { PAYNOW_MOBILE: 'MOBILE', PAYNOW_NRIC: 'NRIC', PAYNOW_UEN: 'UEN' };
const METHOD_OF_TYPE: Record<string, ProxyMethod> = { MOBILE: 'PAYNOW_MOBILE', NRIC: 'PAYNOW_NRIC', UEN: 'PAYNOW_UEN' };
const LOOKUP_GONE = ['PROXY_LOOKUP_NOT_FOUND', 'PROXY_LOOKUP_ALREADY_CONFIRMED', 'PROXY_LOOKUP_EXPIRED'];

/** Pay a PayNow proxy or a scanned QR: check the name, then amount, review and pay; the server confirms the lookup. */
export function PayProxy({ mode, paymentType, accounts, payee: savedPayee, again, onExit, onOpenMoneyLock, onOpenLimits }: Props) {
  const configured = mode === 'proxy' ? (paymentType ?? null) : null;
  const title = configured?.name ?? t(mode === 'qr' ? 'qr.title' : 'pn.title');
  const methods = configured?.proxyMethods ?? PROXY_METHODS;
  const [from, setFrom] = useSource(accounts, again?.fromAccountId);
  const currency = from?.balance.currency ?? 'SGD';
  /** The saved payee being paid, until the customer chooses another one. */
  const [payee, setPayee] = useState(savedPayee);
  const [step, setStep] = useState<Step>('to');
  const [draft, setDraft] = useState<ProxyDraft>({ method: METHOD_OF_TYPE[payee?.proxyType ?? ''] ?? methods[0] ?? 'PAYNOW_MOBILE', text: '' });
  const [qrText, setQrText] = useState('');
  const [lookup, setLookup] = useState<ProxyLookup | null>(null);
  const [checking, setChecking] = useState(false);
  const attempt = useAttempt('check');
  const { notice } = attempt;
  const [text, setText] = useState(again?.amount ? toAmountInput(again.amount) : '');
  const [paymentId, setPaymentId] = useState<string | null>(null);
  const [rejection, setRejection] = useState<Rejection | null>(null);
  const lookupKey = useRef<string | null>(null);
  const intentKey = useRef<string | null>(null);

  const proxyMethod = payee?.proxyType ? (METHOD_OF_TYPE[payee.proxyType] ?? draft.method) : draft.method;
  const value = payee?.proxyValue ?? proxyValueOf(draft);
  const qr = lookup?.qr;
  const fixed = mode === 'qr' && qr?.amount && !qr.amountEditable ? qr.amount : null;
  const minor = parseAmountInput(text, currency);
  const amount = fixed ?? (minor === null ? null : { currency, amountMinor: minor });
  const shownName = mode === 'qr' ? (qr?.merchantName ?? lookup?.payeeNameMasked ?? '') : (lookup?.payeeNameMasked ?? lookup?.proxyValueMasked ?? '');

  /** Checks the name; a used name check cannot pay again, so a new amount after a refusal checks it once more. */
  const check = (next: Step = 'name') => {
    setChecking(true);
    attempt.dismiss();
    lookupKey.current ??= crypto.randomUUID();
    const body = mode === 'qr' ? { method: QR_METHOD, qrPayload: qrText.trim() } : { method: proxyMethod, value };
    createLookup(body, lookupKey.current).then(
      (l) => {
        setChecking(false);
        setLookup(l);
        if (l.qr?.amount) setText(toAmountInput(l.qr.amount));
        setStep(next);
      },
      (e: unknown) => {
        lookupKey.current = null;
        setChecking(false);
        attempt.fail(e);
      },
    );
  };

  useEffect(() => {
    if (payee?.proxyValue) check();
  }, []); // eslint-disable-line react-hooks/exhaustive-deps

  const restart = () => {
    lookupKey.current = null;
    intentKey.current = null;
    setLookup(null);
    setPaymentId(null);
    setRejection(null);
    attempt.dismiss();
    if (!fixed) setText('');
    setStep('to');
    if (payee?.proxyValue) setTimeout(check, 0);
  };
  /** The bank does not take this payee: an empty entry step, without the saved payee or the scanned code, which would be refused again. */
  const choosePayee = () => {
    lookupKey.current = null;
    intentKey.current = null;
    setPayee(null);
    setDraft({ method: methods[0] ?? 'PAYNOW_MOBILE', text: '' });
    setQrText('');
    setLookup(null);
    setPaymentId(null);
    setRejection(null);
    attempt.dismiss();
    setText('');
    setStep('to');
  };
  /** Back to the amount for the same payee, as a new intent, after a fresh name check. */
  const changeAmount = (next = '') => {
    lookupKey.current = null;
    intentKey.current = null;
    setPaymentId(null);
    setRejection(null);
    setText(next);
    check('amount');
  };

  if (!from) return null;

  if (notice) {
    const retry = notice.tone === 'wait';
    // At the review only the name check has run out, so a saved payee is still good. Anywhere else the payee itself failed the check.
    const sameSaved = !!payee && step === 'review';
    const change = t(mode === 'qr' ? 'reject.scanAgain' : sameSaved ? 'reject.checkAgain' : 'acct.changeNumber');
    const onChange = payee && !sameSaved ? choosePayee : restart;
    return (
      <NoticeView
        title={notice.title}
        body={notice.body}
        tone={notice.tone}
        primary={{ label: retry ? t('common.retry') : change, disabled: retry && attempt.waiting, onClick: retry ? (step === 'to' ? () => check() : restart) : onChange }}
        secondary={{ label: t('reject.close'), onClick: onExit }}
      />
    );
  }

  switch (step) {
    case 'to':
      return mode === 'qr' ? (
        <QrEntry
          text={qrText}
          onText={(v) => {
            setQrText(v);
            lookupKey.current = null;
          }}
          checking={checking}
          onBack={onExit}
          onNext={() => check()}
        />
      ) : (
        <ProxyEntry
          title={title}
          methods={methods}
          draft={draft}
          onDraft={(d) => {
            setDraft(d);
            lookupKey.current = null;
          }}
          checking={checking}
          onBack={onExit}
          onNext={() => check()}
        />
      );
    case 'name':
      return (
        <div className="view">
          <AppBar title={title} onBack={payee ? onExit : () => setStep('to')} />
          <div className="content">
            <div className="caps accent fieldlbl">{t(mode === 'qr' ? 'qr.merchant' : 'pn.registeredTo')}</div>
            <div className="namecard">
              <div className="n" data-testid="lookup-name">
                {shownName}
              </div>
              <div className="s">{lookup?.proxyValueMasked}</div>
            </div>
            <p className="hint">{t(fixed ? 'qr.fixed' : 'pn.looksRight')}</p>
          </div>
          <Dock>
            <button type="button" className="btn primary" onClick={() => setStep(fixed ? 'review' : 'amount')}>
              {t('common.continue')}
            </button>
          </Dock>
        </div>
      );
    case 'amount':
      return (
        <PayAmount
          title={configured?.name}
          name={shownName}
          sub={lookup?.proxyValueMasked ?? ''}
          from={from}
          text={text}
          currency={currency}
          canReview={!!amount}
          onText={(v) => {
            setText(v);
            intentKey.current = null;
          }}
          onBack={() => setStep('name')}
          onReview={() => setStep('review')}
        />
      );
    case 'source':
      return (
        <SourcePicker
          accounts={accounts}
          selected={from.accountId}
          onBack={() => setStep('review')}
          onChoose={(a) => {
            setFrom(a);
            intentKey.current = null;
            setStep('review');
          }}
        />
      );
    case 'review':
      return amount && lookup ? (
        <Review
          from={from}
          many={accounts.length > 1}
          name={shownName}
          masked={lookup.proxyValueMasked}
          mode={mode}
          typeName={configured?.name}
          paymentType={configured?.type ?? (mode === 'qr' ? 'SGQR' : 'PAYNOW_PROXY')}
          amount={amount}
          reference={qr?.reference}
          lookup={lookup}
          payee={mode === 'qr' ? null : (payee ?? null)}
          qrPayload={qrText.trim()}
          intentKey={intentKey}
          onBack={() => setStep(fixed ? 'name' : 'amount')}
          onPickSource={() => setStep('source')}
          onGone={(e) => attempt.fail(e)}
          onAccepted={(id) => {
            setPaymentId(id);
            setStep('sending');
          }}
        />
      ) : null;
    case 'sending': {
      const type = PROXY_TYPE[proxyMethod];
      const save: SavePayee | undefined =
        mode === 'proxy' && !payee && lookup?.payeeNameMasked
          ? {
              label: lookup.payeeNameMasked,
              input: { name: lookup.payeeNameMasked, proxyType: type, proxyValue: value },
              binding: { payeeType: 'PROXY', payeeRef: `${type}:${value}` },
            }
          : undefined;
      return paymentId && amount ? (
        <Sending
          paymentId={paymentId}
          amount={amount}
          name={shownName}
          firstPayment={!payee || payee.newPayee === true}
          rows={[
            ...(configured ? [[t('pn.rowType'), configured.name] as const] : []),
            [t(mode === 'qr' ? 'qr.rowFor' : 'pn.rowTo'), lookup?.proxyValueMasked ?? ''],
            [t('acct.rowFrom'), `${from.name} ••• ${from.maskedNumber}`],
          ]}
          savePayee={save}
          onReject={(r) => {
            setRejection(r);
            setStep('rejected');
          }}
          onExit={onExit}
        />
      ) : null;
    }
    case 'rejected':
      return (
        <HarbourRefusal
          route={mode === 'qr' ? 'qr' : 'paynow'}
          paymentId={paymentId}
          rejection={rejection}
          amount={amount}
          toName={shownName}
          typeName={configured?.name}
          amountEditable={!fixed}
          onSend={changeAmount}
          onChange={() => changeAmount()}
          onAgain={restart}
          onChoosePayee={choosePayee}
          onExit={onExit}
          onOpenMoneyLock={onOpenMoneyLock}
          onOpenLimits={onOpenLimits}
        />
      );
  }
}

function Review(props: {
  from: Account;
  many: boolean;
  name: string;
  masked: string;
  mode: Mode;
  paymentType: string;
  /** The bank's name of a type it added; the built-in types show none. */
  typeName: string | undefined;
  amount: { currency: string; amountMinor: number };
  reference: string | undefined;
  lookup: ProxyLookup;
  /** The saved payee being paid. A scanned code never names one, so it is a new payee each time. */
  payee: Payee | null;
  qrPayload: string;
  intentKey: { current: string | null };
  onBack: () => void;
  onPickSource: () => void;
  onGone: (e: ApiError) => void;
  onAccepted: (paymentId: string) => void;
}) {
  const { from, amount, lookup, payee } = props;
  const create = useCreatePayment();
  const [busy, setBusy] = useState(false);
  const attempt = useAttempt('payment');

  const fail = (e: unknown) => {
    setBusy(false);
    if (e instanceof ApiError && e.code && LOOKUP_GONE.includes(e.code)) return props.onGone(e);
    attempt.fail(e);
  };

  const pay = () => {
    const key = (props.intentKey.current ??= crypto.randomUUID());
    create.mutate(
      {
        idempotencyKey: key,
        body: {
          type: props.paymentType,
          fromAccountId: from.accountId,
          lookupId: lookup.lookupId,
          amount,
          ...(payee ? { payeeId: payee.payeeId } : {}),
          ...(props.mode === 'qr' ? { qrPayload: props.qrPayload } : {}),
          ...(props.reference ? { reference: props.reference } : {}),
        },
      },
      {
        onSuccess: (a) => {
          setBusy(false);
          props.onAccepted(a.paymentId);
        },
        onError: fail,
      },
    );
  };

  return (
    <JourneyView
      title={t('acct.review')}
      onBack={props.onBack}
      after={
        <Dock>
          <button type="button" className="btn primary" disabled={busy || create.isPending || attempt.waiting} onClick={() => {
              setBusy(true);
              attempt.clear();
              pay();
            }}>
            {busy || create.isPending ? t('transfer.working') : attempt.notice?.tone === 'wait' ? t('common.retry') : t('acct.send', { amount: formatMoney(amount) })}
          </button>
        </Dock>
      }
    >
        <div className="caps">{t('acct.paying')}</div>
        <MoneyDisplay money={amount} className="big disp" />
        <dl className="jrows">
          <Row k={t('acct.rowTo')} v={props.name} />
          {props.typeName ? <Row k={t('pn.rowType')} v={props.typeName} /> : null}
          <Row k={t(props.mode === 'qr' ? 'qr.rowFor' : 'pn.rowTo')} v={props.masked} />
          {props.reference ? <Row k={t('receipt.reference')} v={props.reference} /> : null}
          <SourceRow account={from} many={props.many} onPick={props.onPickSource} />
          <Row k={t('acct.arrives')} v={t('acct.instantly')} />
        </dl>
        {!payee || payee.newPayee ? <p className="hint">{t('acct.newPayee')}</p> : null}
        <FailureLine notice={attempt.notice} />
    </JourneyView>
  );
}
