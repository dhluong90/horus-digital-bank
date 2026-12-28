import type { Again } from '../confirm/again';
import { useRef, useState } from 'react';
import { ApiError, isUnknown } from '../../api/client';
import { requestFxQuote, useCorridors, type Corridor, type CorridorRoute, type FxQuote } from '../../api/overseasApi';
import { createLookup } from '../../api/proxyApi';
import { useCreatePayment } from '../../api/queries';
import type { Account, Money, ProxyLookup } from '../../api/types';
import { NoticeView } from '../../components/NoticeView';
import { t } from '../../i18n';
import { formatMoney, parseAmountInput, toAmountInput } from '../../money';
import { useAttempt } from '../payacct/useAttempt';
import { useSource } from '../payacct/useSource';
import { Amount, Countries, NameFound, Purposes, Routes, WhoBank, WhoProxy } from './Entry';
import { CheckingView, GivenUpView } from '../checking/Checking';
import { forget, keep, openOrder, ownerOf, type OpenOrder } from '../checking/openOrder';
import { useOpenOrder } from '../checking/useOpenOrder';
import { useWhatBecame, type SentOrder } from '../checking/useWhatBecame';
import { NotSent, Order } from './Order';
import { QuoteView } from './Quote';
import { Tracking } from './Tracking';
import { creditorOf, fieldsOf, PAYMENT_TYPE, totalFor, type RouteKind, type Typed } from './logic';
import './overseas.css';

type Step = 'country' | 'route' | 'who' | 'name' | 'purpose' | 'amount' | 'quote' | 'cap' | 'refused' | 'checking' | 'notSent' | 'gaveUp' | 'order' | 'track';
type Bearer = 'OUR' | 'SHA' | 'BEN';

/** The bank's own words for a refusal, as given. */
const wordsOf = (e: unknown) => (e instanceof ApiError ? e.problem.detail : null);

/** Allowed for between the bank's own clocks, before a rate counts as over. */
const MARGIN_MS = 10_000;
/** The services refuse to start with a longer hold of a rate than 180 seconds (D-133). */
const LONGEST_MS = 180_000 + MARGIN_MS;

function Checking({ order, onExit, ...rest }: Omit<Parameters<typeof useWhatBecame>[0], 'longestMs'> & { onExit: () => void }) {
  return <CheckingView {...useWhatBecame({ order, ...rest, longestMs: LONGEST_MS })} startedAt={order.startedAt} onExit={onExit} />;
}

interface Props {
  accounts: ReadonlyArray<Account>;
  again?: Again | null;
  onExit: () => void;
  onActivity: () => void;
}

/** Pay abroad: country, who, purpose, amount, a firm quote, the masked beneficiary, sign, track. */
export function Overseas(props: Props) {
  const open = useOpenOrder('overseas', props.accounts);
  return open === undefined ? <div className="view" aria-busy="true" /> : <Journey {...props} found={open} />;
}

function Journey({ accounts, again, found: earlierOne, onExit, onActivity }: Props & { found: OpenOrder | null }) {
  const corridors = useCorridors();
  const create = useCreatePayment();
  const [from] = useSource(accounts, again?.fromAccountId);
  const [step, setStep] = useState<Step>(earlierOne ? 'checking' : 'country');
  const [open, setOpen] = useState(earlierOne);
  const [sent, setSent] = useState<SentOrder | null>(null);
  const [corridor, setCorridor] = useState<Corridor | null>(null);
  const [route, setRoute] = useState<CorridorRoute | null>(null);
  const [typed, setTyped] = useState<Typed>({});
  const [proxyMethod, setProxyMethod] = useState('');
  const [proxyValue, setProxyValue] = useState('');
  const [lookup, setLookup] = useState<ProxyLookup | null>(null);
  const [checking, setChecking] = useState(false);
  const [purpose, setPurpose] = useState<string | null>(null);
  const [text, setText] = useState('');
  const [quote, setQuote] = useState<FxQuote | null>(null);
  const quoteGotAt = useRef(0);
  const [bearer, setBearer] = useState<Bearer>('SHA');
  const [moved, setMoved] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  // The name and the rate are checks; only the order sends money, so only it can have an unknown result.
  const check = useAttempt('check');
  const order = useAttempt('order');
  const failed = order.notice ? order : check;
  const [placed, setPlaced] = useState<{ paymentId: string; route: RouteKind; debit: Money; afterCheck: boolean } | null>(null);
  const [trackFor, setTrackFor] = useState<{ who: string; gets: Money | null } | null>(null);
  const lookupKey = useRef<string | null>(null);
  const orderKeys = useRef(new Map<string, string>());

  if (!from) return null;
  const fields = route ? fieldsOf(route) : [];
  const proxyMethods = route?.identifierMethods ?? [];
  const who = route?.route === 'PAYNOW_XB' ? (lookup?.payeeNameMasked ?? lookup?.proxyValueMasked ?? '') : (typed['NAME'] ?? '').trim();

  const pickRoute = (c: Corridor, r: CorridorRoute) => {
    setCorridor(c);
    setRoute(r);
    setProxyMethod(r.identifierMethods[0] ?? '');
    // The amount of the payment that was not sent is in one country's currency: it is only filled in for that one.
    if (again?.amount) setText(again.amount.currency === c.currency ? toAmountInput(again.amount) : '');
    setStep('who');
  };

  const afterWho = () => setStep(route?.purposeRequired ? 'purpose' : 'amount');

  const checkName = () => {
    setChecking(true);
    check.dismiss();
    lookupKey.current ??= crypto.randomUUID();
    createLookup({ method: proxyMethod, value: proxyValue.trim() }, lookupKey.current).then(
      (l) => {
        setChecking(false);
        setLookup(l);
        setStep('name');
      },
      (e: unknown) => {
        lookupKey.current = null;
        setChecking(false);
        check.fail(e, wordsOf(e));
        setStep('refused');
      },
    );
  };

  const getQuote = (minor: number, previous: FxQuote | null) => {
    if (!corridor || !route) return;
    setBusy(true);
    check.dismiss();
    requestFxQuote({ paymentType: PAYMENT_TYPE[route.route], debtorAccount: { accountId: from.accountId }, country: corridor.country, creditAmount: { currency: corridor.currency, amountMinor: minor } }).then(
      (q) => {
        setBusy(false);
        const b: Bearer = q.feeOptions.some((o) => o.chargeBearer === bearer) ? bearer : ((q.feeOptions[0]?.chargeBearer as Bearer | undefined) ?? 'SHA');
        setBearer(b);
        quoteGotAt.current = performance.now();
        setQuote(q);
        setMoved(previous ? movedText(totalFor(previous, b), totalFor(q, b)) : null);
        setStep('quote');
      },
      (e: unknown) => {
        setBusy(false);
        check.fail(e, wordsOf(e));
        setStep(e instanceof ApiError && e.code === 'CORRIDOR_CAP_EXCEEDED' ? 'cap' : 'refused');
      },
    );
  };

  const minor = corridor ? parseAmountInput(text, corridor.currency) : null;

  const place = async () => {
    if (!quote || !corridor || !route) return;
    const total = totalFor(quote, bearer);
    if (!total) return;
    setBusy(true);
    // Another window of the app may have sent an order that is still open: that one is settled first.
    const ik = `${quote.quoteId}:${bearer}`;
    const key = orderKeys.current.get(ik) ?? crypto.randomUUID();
    let earlier: OpenOrder | null;
    let owner: string;
    try {
      earlier = await openOrder('overseas', accounts);
      owner = await ownerOf(key, from.accountId);
    } catch {
      // Without a note an answer that is lost could not be looked for later, so nothing goes out.
      setBusy(false);
      setStep('notSent');
      return;
    }
    if (earlier) {
      setBusy(false);
      setSent(null);
      setOpen(earlier);
      setStep('checking');
      return;
    }
    orderKeys.current.set(ik, key);
    const request: SentOrder = {
      idempotencyKey: key,
      body: {
        type: PAYMENT_TYPE[route.route],
        fromAccountId: from.accountId,
        amount: total,
        creditorAccount: creditorOf({
          route: route.route,
          country: corridor.country,
          quote,
          chargeBearer: bearer,
          purposeCode: route.purposeRequired ? (purpose ?? undefined) : undefined,
          fields,
          typed,
          proxy: route.route === 'PAYNOW_XB' && lookup ? { method: proxyMethod, value: proxyValue.trim(), lookupId: lookup.lookupId } : undefined,
        }),
      },
    };
    // Kept before it goes: the app may be closed before the answer comes.
    const mine: OpenOrder = {
      requestKey: key,
      form: 'overseas',
      owner,
      route: route.route,
      startedAt: new Date(Date.parse(quote.quotedAt) + performance.now() - quoteGotAt.current).toISOString(),
      overAt: new Date(Date.parse(quote.expiresAt) + MARGIN_MS).toISOString(),
    };
    keep(mine);
    create.mutateAsync(request).then(
      (a) => {
        setBusy(false);
        found(a.paymentId, mine, total, false);
      },
      (e: unknown) => {
        setBusy(false);
        if (isUnknown(e)) {
          setSent(request);
          setOpen(mine);
          setStep('checking');
          return;
        }
        forget(mine.requestKey);
        order.fail(e, wordsOf(e));
        setStep('refused');
      },
    );
  };

  /** The bank holds the order: from here it is followed by its own id. */
  const found = (paymentId: string, of: OpenOrder, debit: Money, afterCheck: boolean) => {
    forget(of.requestKey);
    setPlaced({ paymentId, route: of.route === 'PAYNOW_XB' ? 'PAYNOW_XB' : 'SWIFT', debit, afterCheck });
    setStep('order');
  };

  /** Only once it is certain that the order before it sends nothing. */
  const newRate = () => {
    setPlaced(null);
    if (quote) getQuote(quote.creditAmount.amountMinor, quote);
    else setStep('country');
  };

  switch (step) {
    case 'country':
      return (
        <Countries
          corridors={corridors.data ?? []}
          loading={corridors.isPending}
          failed={corridors.isLoadingError}
          onBack={onExit}
          onPick={(c) => {
            setCorridor(c);
            const only = c.routes.length === 1 ? c.routes[0] : undefined;
            if (only) pickRoute(c, only);
            else setStep('route');
          }}
        />
      );
    case 'route':
      return corridor ? <Routes corridor={corridor} onBack={() => setStep('country')} onPick={(r) => pickRoute(corridor, r)} /> : null;
    case 'who':
      if (!corridor || !route) return null;
      return route.route === 'PAYNOW_XB' ? (
        <WhoProxy
          methods={proxyMethods}
          method={proxyMethod}
          value={proxyValue}
          checking={checking}
          onMethod={(m) => {
            setProxyMethod(m);
            setProxyValue('');
            lookupKey.current = null;
          }}
          onValue={(v) => {
            setProxyValue(v);
            lookupKey.current = null;
          }}
          onBack={() => setStep(corridor.routes.length > 1 ? 'route' : 'country')}
          onNext={checkName}
        />
      ) : (
        <WhoBank corridor={corridor} fields={fields} typed={typed} onTyped={setTyped} onBack={() => setStep(corridor.routes.length > 1 ? 'route' : 'country')} onNext={afterWho} />
      );
    case 'name':
      return <NameFound name={lookup?.payeeNameMasked ?? lookup?.proxyValueMasked ?? ''} masked={lookup?.proxyValueMasked ?? ''} onBack={() => setStep('who')} onNext={afterWho} />;
    case 'purpose':
      return route ? <Purposes route={route} selected={purpose} onPick={setPurpose} onBack={() => setStep('who')} onNext={() => setStep('amount')} /> : null;
    case 'amount':
      return corridor ? (
        <Amount
          currency={corridor.currency}
          who={who}
          text={text}
          busy={busy}
          error={null}
          onText={setText}
          onBack={() => setStep(route?.purposeRequired ? 'purpose' : route?.route === 'PAYNOW_XB' ? 'name' : 'who')}
          onNext={() => minor !== null && getQuote(minor, null)}
        />
      ) : null;
    case 'quote':
      return quote ? (
        <QuoteView
          quote={quote}
          bearer={bearer}
          moved={moved}
          busy={busy || create.isPending}
          error={null}
          onBearer={(b) => {
            setBearer(b);
            setMoved(null);
          }}
          onContinue={() => void place()}
          onNewRate={() => getQuote(quote.creditAmount.amountMinor, quote)}
          onBack={() => !busy && setStep('amount')}
        />
      ) : null;
    case 'cap': {
      const other = corridor?.routes.find((r) => r.route !== route?.route);
      return (
        <NoticeView
          title={t('os.cap.title')}
          body={check.notice?.body ?? ''}
          tone="wait"
          icon="info"
          primary={{ label: t('os.cap.change'), onClick: () => setStep('amount') }}
          {...(other && corridor ? { secondary: { label: t(`os.cap.other.${other.route}` as 'os.cap.other.SWIFT'), onClick: () => pickRoute(corridor, other) } } : { secondary: { label: t('reject.close'), onClick: onExit } })}
        />
      );
    }
    case 'refused':
      return (
        <NoticeView
          title={failed.notice?.title || t('os.error.title')}
          body={failed.notice?.body ?? ''}
          tone="wait"
          primary={{
            label: t('os.error.retry'),
            disabled: failed.waiting,
            onClick: () => {
              order.dismiss();
              setStep(quote ? 'quote' : 'who');
            },
          }}
          secondary={{ label: t('reject.close'), onClick: onExit }}
        />
      );
    case 'checking':
      return open ? (
        <Checking
          order={open}
          sent={sent}
          onStarted={(p) => found(p.paymentId, open, p.amount, true)}
          onNone={() => {
            forget(open.requestKey);
            setStep('notSent');
          }}
          onGivenUp={() => setStep('gaveUp')}
          onExit={onExit}
        />
      ) : null;
    case 'notSent':
      return <NotSent line={t('os.rejected.default')} canRequote={quote !== null} onNewRate={newRate} onExit={onExit} />;
    case 'gaveUp': {
      const seen = (then: () => void) => () => {
        if (open) forget(open.requestKey);
        then();
      };
      return <GivenUpView startedAt={open?.startedAt} onActivity={seen(onActivity)} onExit={seen(onExit)} />;
    }
    case 'order':
      return placed ? (
        <Order
          {...placed}
          canRequote={quote !== null}
          onNewRate={newRate}
          onTrack={(w, gets) => {
            setTrackFor({ who: w, gets });
            setStep('track');
          }}
          onExit={onExit}
        />
      ) : null;
    case 'track':
      return placed ? <Tracking paymentId={placed.paymentId} who={trackFor?.who ?? who} route={placed.route} gets={trackFor?.gets ?? null} debit={placed.debit} onBack={() => setStep('order')} onDone={onExit} /> : null;
  }
}

/** "New rate. You now pay S$0.60 more." from two totals in the same currency; whole minor units, no floating point. */
function movedText(before: Money | null, after: Money | null): string | null {
  if (!before || !after || before.currency !== after.currency || before.amountMinor === after.amountMinor) return null;
  const diff = after.amountMinor - before.amountMinor;
  const amount = formatMoney({ currency: after.currency, amountMinor: Math.abs(diff) });
  return t(diff > 0 ? 'os.quote.moved.up' : 'os.quote.moved.down', { amount });
}
