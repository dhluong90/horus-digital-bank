import { useEffect, useRef, useState } from 'react';
import { ApiError } from '../../api/client';
import { confirmLookup, createLookup, QR_METHOD, type ProxyMethod } from '../../api/proxyApi';
import { useCreatePayment } from '../../api/queries';
import type { Account, Payee, ProxyLookup } from '../../api/types';
import { AmountPad } from '../../components/AmountPad';
import { AppBar, Dock, ErrorBanner } from '../../components/Chrome';
import { MoneyDisplay } from '../../components/Money';
import { NoticeView } from '../../components/NoticeView';
import { SourcePicker, SourceRow } from '../../components/SourcePicker';
import { useCooldown } from '../../components/useCooldown';
import { t, type MessageKey } from '../../i18n';
import { formatMoney, parseAmountInput, toAmountInput } from '../../money';
import { REJECTIONS, Sending, Who } from '../payacct/PayAccount';
import { noticeFor, type Notice } from '../payacct/problems';
import { Row, type SavePayee } from '../payacct/Sent';
import { ProxyEntry, proxyValueOf, type ProxyDraft } from './ProxyEntry';
import { QrEntry } from './QrEntry';

type Step = 'to' | 'name' | 'amount' | 'source' | 'review' | 'sending' | 'rejected';
export type Mode = 'proxy' | 'qr';

interface Props {
  mode: Mode;
  accounts: ReadonlyArray<Account>;
  /** A saved PayNow payee: the name check runs at once. */
  payee?: Payee | null | undefined;
  onExit: () => void;
}

const PROXY_TYPE: Record<ProxyMethod, 'MOBILE' | 'NRIC' | 'UEN'> = { PAYNOW_MOBILE: 'MOBILE', PAYNOW_NRIC: 'NRIC', PAYNOW_UEN: 'UEN' };
const METHOD_OF_TYPE: Record<string, ProxyMethod> = { MOBILE: 'PAYNOW_MOBILE', NRIC: 'PAYNOW_NRIC', UEN: 'PAYNOW_UEN' };
const LOOKUP_GONE = ['PROXY_LOOKUP_NOT_FOUND', 'PROXY_LOOKUP_ALREADY_CONFIRMED', 'PROXY_LOOKUP_EXPIRED'];
const REASONS = [...REJECTIONS, 'QR_AMOUNT_MISMATCH', 'QR_REFERENCE_MISMATCH', 'QR_EXPIRED'];

/** Pay a PayNow proxy or a scanned QR: check the name, then amount, review (which confirms the name) and pay. */
export function PayProxy({ mode, accounts, payee, onExit }: Props) {
  const [fromId, setFromId] = useState<string | null>(null);
  const from = accounts.find((a) => a.accountId === fromId) ?? accounts[0];
  const currency = from?.balance.currency ?? 'SGD';
  const [step, setStep] = useState<Step>('to');
  const [draft, setDraft] = useState<ProxyDraft>({ method: METHOD_OF_TYPE[payee?.proxyType ?? ''] ?? 'PAYNOW_MOBILE', text: '' });
  const [qrText, setQrText] = useState('');
  const [lookup, setLookup] = useState<ProxyLookup | null>(null);
  const [checking, setChecking] = useState(false);
  const [notice, setNotice] = useState<Notice | null>(null);
  const [text, setText] = useState('');
  const [paymentId, setPaymentId] = useState<string | null>(null);
  const [rejection, setRejection] = useState<{ code: string | null } | null>(null);
  const lookupKey = useRef<string | null>(null);
  const intentKey = useRef<string | null>(null);
  const confirmKey = useRef<string | null>(null);
  const confirmed = useRef(false);

  const proxyMethod = payee?.proxyType ? (METHOD_OF_TYPE[payee.proxyType] ?? draft.method) : draft.method;
  const value = payee?.proxyValue ?? proxyValueOf(draft);
  const qr = lookup?.qr;
  const fixed = mode === 'qr' && qr?.amount && !qr.amountEditable ? qr.amount : null;
  const minor = parseAmountInput(text, currency);
  const amount = fixed ?? (minor === null ? null : { currency, amountMinor: minor });
  const shownName = mode === 'qr' ? (qr?.merchantName ?? lookup?.payeeNameMasked ?? '') : (lookup?.payeeNameMasked ?? lookup?.proxyValueMasked ?? '');

  const check = () => {
    setChecking(true);
    setNotice(null);
    lookupKey.current ??= crypto.randomUUID();
    const body = mode === 'qr' ? { method: QR_METHOD, qrPayload: qrText.trim() } : { method: proxyMethod, value };
    createLookup(body, lookupKey.current).then(
      (l) => {
        setChecking(false);
        setLookup(l);
        if (l.qr?.amount) setText(toAmountInput(l.qr.amount));
        setStep('name');
      },
      (e: unknown) => {
        lookupKey.current = null;
        setChecking(false);
        setNotice(noticeFor(e));
      },
    );
  };

  useEffect(() => {
    if (payee?.proxyValue) check();
  }, []); // eslint-disable-line react-hooks/exhaustive-deps

  const restart = () => {
    lookupKey.current = null;
    intentKey.current = null;
    confirmKey.current = null;
    confirmed.current = false;
    setLookup(null);
    setPaymentId(null);
    setRejection(null);
    setNotice(null);
    if (!fixed) setText('');
    setStep('to');
    if (payee?.proxyValue) setTimeout(check, 0);
  };

  if (!from) return null;

  if (notice) {
    const retry = notice.tone === 'wait';
    return (
      <NoticeView
        title={notice.title}
        body={notice.body}
        tone={notice.tone}
        primary={{ label: retry ? t('common.retry') : t(mode === 'qr' ? 'reject.scanAgain' : 'acct.changeNumber'), onClick: retry && step === 'to' ? check : restart }}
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
          onNext={check}
        />
      ) : (
        <ProxyEntry
          draft={draft}
          onDraft={(d) => {
            setDraft(d);
            lookupKey.current = null;
          }}
          checking={checking}
          onBack={onExit}
          onNext={check}
        />
      );
    case 'name':
      return (
        <div className="view">
          <AppBar title={t(mode === 'qr' ? 'qr.title' : 'pn.title')} onBack={payee ? onExit : () => setStep('to')} />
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
        <div className="view">
          <AppBar title={t('acct.amount')} onBack={() => setStep('name')} />
          <div className="content amountwrap">
            <Who name={shownName} sub={lookup?.proxyValueMasked ?? ''} />
            <AmountPad
              text={text}
              currency={currency}
              onChange={(v) => {
                setText(v);
                intentKey.current = null;
              }}
            />
            <p className="hint">{t('transfer.availableIn', { amount: formatMoney(from.availableBalance), name: from.name })}</p>
          </div>
          <Dock>
            <button type="button" className="btn primary" disabled={!amount} onClick={() => setStep('review')}>
              {t('acct.review')}
            </button>
          </Dock>
        </div>
      );
    case 'source':
      return (
        <SourcePicker
          accounts={accounts}
          selected={from.accountId}
          onBack={() => setStep('review')}
          onChoose={(a) => {
            setFromId(a.accountId);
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
          amount={amount}
          reference={qr?.reference}
          lookup={lookup}
          qrPayload={qrText.trim()}
          intentKey={intentKey}
          confirmKey={confirmKey}
          confirmed={confirmed}
          onBack={() => setStep(fixed ? 'name' : 'amount')}
          onPickSource={() => setStep('source')}
          onGone={(n) => setNotice(n)}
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
          rows={[
            [t(mode === 'qr' ? 'qr.rowFor' : 'pn.rowTo'), lookup?.proxyValueMasked ?? ''],
            [t('acct.rowFrom'), `${from.name} ••• ${from.maskedNumber}`],
          ]}
          savePayee={save}
          onReject={(code) => {
            setRejection({ code });
            setStep('rejected');
          }}
          onExit={onExit}
        />
      ) : null;
    }
    case 'rejected': {
      const raw = rejection?.code && REASONS.includes(rejection.code) ? rejection.code : null;
      // The name is never shown again here: a fresh check shows its own.
      const code = raw === 'NAME_MISMATCH' ? 'CHECK_AGAIN' : raw;
      const again = code === 'CHECK_AGAIN' || !!code?.startsWith('QR_');
      return (
        <NoticeView
          title={code ? t(`reject.${code}.title` as MessageKey) : t('reject.default.title')}
          body={code ? t(`reject.${code}.body` as MessageKey) : t('reject.default.body')}
          tone={code === 'HUB_REJECTED' || again || code === 'NEW_PAYEE_CAP_EXCEEDED' ? 'error' : 'wait'}
          primary={{ label: again ? t(code === 'CHECK_AGAIN' ? 'reject.checkAgain' : 'reject.scanAgain') : t('reject.again'), onClick: restart }}
          secondary={{ label: t('reject.close'), onClick: onExit }}
        />
      );
    }
  }
}

function Review(props: {
  from: Account;
  many: boolean;
  name: string;
  masked: string;
  mode: Mode;
  amount: { currency: string; amountMinor: number };
  reference: string | undefined;
  lookup: ProxyLookup;
  qrPayload: string;
  intentKey: { current: string | null };
  confirmKey: { current: string | null };
  confirmed: { current: boolean };
  onBack: () => void;
  onPickSource: () => void;
  onGone: (n: Notice) => void;
  onAccepted: (paymentId: string) => void;
}) {
  const { from, amount, lookup } = props;
  const create = useCreatePayment();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<Notice | null>(null);
  const cooldown = useCooldown();

  const fail = (e: unknown) => {
    setBusy(false);
    const n = noticeFor(e);
    if (e instanceof ApiError && e.code && LOOKUP_GONE.includes(e.code)) return props.onGone(n);
    setError(n);
    if (n.retryAfterSeconds) cooldown.start(n.retryAfterSeconds);
  };

  const pay = () => {
    const key = (props.intentKey.current ??= crypto.randomUUID());
    create.mutate(
      {
        idempotencyKey: key,
        body: {
          type: props.mode === 'qr' ? 'SGQR' : 'PAYNOW_PROXY',
          fromAccountId: from.accountId,
          lookupId: lookup.lookupId,
          amount,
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

  // Sending confirms the name the customer just saw, once, then pays with the same lookupId.
  const send = async () => {
    setBusy(true);
    setError(null);
    if (!props.confirmed.current) {
      try {
        await confirmLookup(lookup.lookupId, (props.confirmKey.current ??= crypto.randomUUID()));
        props.confirmed.current = true;
      } catch (e) {
        return fail(e);
      }
    }
    pay();
  };

  return (
    <div className="view">
      <AppBar title={t('acct.review')} onBack={props.onBack} />
      <div className="content">
        <div className="caps">{t('acct.paying')}</div>
        <MoneyDisplay money={amount} className="big disp" />
        <dl className="panelcard oc-body" style={{ padding: '4px 16px', marginTop: 20 }}>
          <Row k={t('acct.rowTo')} v={props.name} />
          <Row k={t(props.mode === 'qr' ? 'qr.rowFor' : 'pn.rowTo')} v={props.masked} />
          {props.reference ? <Row k={t('receipt.reference')} v={props.reference} /> : null}
          <SourceRow account={from} many={props.many} onPick={props.onPickSource} />
          <Row k={t('acct.arrives')} v={t('acct.instantly')} />
        </dl>
        {error ? (
          <ErrorBanner>
            {error.title}. {error.body}
          </ErrorBanner>
        ) : null}
      </div>
      <Dock>
        <button type="button" className="btn primary" disabled={busy || create.isPending || cooldown.active} onClick={() => void send()}>
          {busy || create.isPending ? t('transfer.working') : t('acct.send', { amount: formatMoney(amount) })}
        </button>
      </Dock>
    </div>
  );
}
