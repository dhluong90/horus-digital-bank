import { useQuery } from '@tanstack/react-query';
import { useEffect, useRef } from 'react';
import { HarbourScene } from '../../components/Harbour';
import { Icon } from '../../components/Icon';
import { t, type MessageKey } from '../../i18n';
import { formatMoneyShort, sharePercent, toAmountInput, type Money } from '../../money';
import { LockedRefusal } from '../moneylock/LockedRefusal';
import { formatInstant, now, untilParts } from '../../clock';
import type { DailyLimit } from '../../api/types';
import { NothingSent } from './NothingSent';
import { refusalFor, type PayRoute, type RefusalAction, type RefusalPlan, type Rejection } from './refusal';
import { closedPayment } from './resolve';

export interface RefusalProps {
  route: PayRoute;
  rejection: Rejection | null;
  amount: Money | null;
  /** Name of the account or payee the money was going to. */
  toName: string;
  /** The bank's name of a payment type it added: a limit is then said to be that type's, not every payment's (#682). */
  typeName?: string | undefined;
  /** The payment, for the time a cooling-off ends. */
  paymentId?: string | null | undefined;
  /** False when the amount cannot change (a QR that fixes it). */
  amountEditable?: boolean | undefined;
  /** The name the customer typed, shown when the receiving bank's name did not match. */
  enteredName?: string | undefined;
  /** Start the amount step again with this amount, as a new intent. */
  onSend?: ((amountText: string) => void) | undefined;
  /** Back to the amount, as a new intent. */
  onChange: () => void;
  /** Start the payment again; defaults to `onChange`. */
  onAgain?: (() => void) | undefined;
  /** Pay someone else: the refused payee, saved or typed, is not kept; defaults to `onAgain`. */
  onChoosePayee?: (() => void) | undefined;
  onExit: () => void;
  /** Opens Money Lock from the refusal about locked money. */
  onOpenMoneyLock?: (() => void) | undefined;
  /** Opens Limits from a refusal by the customer's own limit. */
  onOpenLimits?: (() => void) | undefined;
}

/** A payment the bank refused, the same screen on every payment route. Calm, specific, and always with a next step. */
export function HarbourRefusal(props: RefusalProps) {
  const limit = props.rejection?.limit ?? null;
  const sheet = useRef<HTMLDivElement>(null);
  // The button that sent the payment is gone: a keyboard or screen reader user starts at the heading, not at the top of the page.
  useEffect(() => {
    const heading = sheet.current?.querySelector('h1');
    heading?.setAttribute('tabindex', '-1');
    heading?.focus({ preventScroll: true });
  }, []);
  const plan = refusalFor(props.rejection?.code ?? null, props.route, {
    amountEditable: props.amountEditable ?? true,
    canOpenMoneyLock: !!props.onOpenMoneyLock,
    noLimitLeft: limit !== null && canSend(limit) === null,
    sendableKnown: !!limit?.sendable,
    onePaymentZero: limit !== null && canSend(limit) === null && limit.remaining.amountMinor > 0,
    canChangeLimit: !!limit?.ownLimit && !!props.onOpenLimits,
  });
  return (
    <div className="view result">
      <HarbourScene className="scene" viewBox="140 150 250 160" align="xMidYMid slice" />
      <button type="button" className="back" onClick={props.onExit} aria-label={t('common.back')}>
        <Icon name="back" />
      </button>
      <div className="lsheet" ref={sheet}>
        {plan.kind === 'dailyLimit' ? (
          <OverLimit plan={plan} {...props} />
        ) : plan.kind === 'onePayment' ? (
          <OverOnePayment plan={plan} {...props} />
        ) : plan.kind === 'limitZero' ? (
          <LimitZero plan={plan} {...props} />
        ) : plan.kind === 'locked' ? (
          <LockedRefusal message={t(bodyKey(plan))}>
            <Actions plan={plan} props={props} />
          </LockedRefusal>
        ) : plan.kind === 'coolingOff' ? (
          <CoolingOff plan={plan} {...props} />
        ) : (
          <Refused plan={plan} {...props} />
        )}
      </div>
    </div>
  );
}

/** What can still be sent now: the server's figure over every limit, or what is left of the day from an older server. */
function canSend(limit: DailyLimit): Money | null {
  const most = limit.sendable ?? limit.remaining;
  return most.amountMinor > 0 ? most : null;
}

type Step = Exclude<RefusalAction, 'sendLeft'>;

const LABEL: Record<Step, MessageKey> = {
  change: 'reject.change',
  again: 'reject.again',
  checkAgain: 'reject.checkAgain',
  choosePayee: 'reject.choosePayee',
  scanAgain: 'reject.scanAgain',
  payAgain: 'reject.holdAgain',
  moneyLock: 'ml.refusal.open',
  changeLimit: 'limit.change',
  home: 'reject.close',
  done: 'common.done',
};

function handlerOf(action: Step, p: RefusalProps): () => void {
  switch (action) {
    case 'change':
      return p.onChange;
    case 'again':
    case 'checkAgain':
    case 'scanAgain':
    case 'payAgain':
      return p.onAgain ?? p.onChange;
    case 'choosePayee':
      return p.onChoosePayee ?? p.onAgain ?? p.onChange;
    case 'moneyLock':
      return p.onOpenMoneyLock ?? p.onExit;
    case 'changeLimit':
      return p.onOpenLimits ?? p.onExit;
    case 'home':
    case 'done':
      return p.onExit;
  }
}

/** The next steps: the first as the primary button, the rest quiet. Sending what is left leads when the limit leaves some. */
function Actions({ plan, props, remaining = null }: { plan: RefusalPlan; props: RefusalProps; remaining?: Money | null }) {
  const steps = plan.actions.filter((a): a is Step => a !== 'sendLeft');
  const onSend = props.onSend;
  if (plan.actions.includes('sendLeft') && remaining && onSend) {
    return (
      <div className="opts">
        <button type="button" className="btn primary" onClick={() => onSend(toAmountInput(remaining))}>
          {t('limit.sendNow', { amount: formatMoneyShort(remaining) })}
        </button>
        <div className="foot">
          {steps.map((a) => (
            <button type="button" className="link" key={a} onClick={handlerOf(a, props)}>
              {t(LABEL[a])}
            </button>
          ))}
        </div>
      </div>
    );
  }
  return (
    <div className="opts">
      {steps.map((a, i) => (
        <button type="button" className={i === 0 ? 'btn primary' : 'btn quiet'} key={a} onClick={handlerOf(a, props)}>
          {t(LABEL[a])}
        </button>
      ))}
    </div>
  );
}

const titleKey = (plan: RefusalPlan): MessageKey => (plan.wording === 'default' ? 'reject.default.title' : (`reject.${plan.wording}.title` as MessageKey));
const bodyKey = (plan: RefusalPlan): MessageKey => (plan.wording === 'default' ? 'reject.default.body' : (`reject.${plan.wording}.body` as MessageKey));

/** Our sentence for a mapped reason; the bank's only where the plan asks for it, with ours when the bank sent none. */
function bodyOf(plan: RefusalPlan, rejection: Rejection | null): string | null {
  switch (plan.body) {
    case 'none':
      return null;
    case 'bank':
      return rejection?.message ?? t(bodyKey(plan));
    case 'ours':
      return t(bodyKey(plan));
  }
}

const titleOf = (plan: RefusalPlan, amount: Money | null, type?: string): string => {
  if (!plan.namesAmount || !amount) return t(titleKey(plan));
  const asked = formatMoneyShort(amount);
  return type ? t('reject.PER_PAYMENT_LIMIT_EXCEEDED.titleNamed', { amount: asked, type }) : t('reject.PER_PAYMENT_LIMIT_EXCEEDED.titleAmount', { amount: asked });
};

function Refused(props: RefusalProps & { plan: RefusalPlan }) {
  const { plan, rejection, amount, enteredName } = props;
  const title = titleOf(plan, amount, props.typeName);
  const body = bodyOf(plan, rejection);
  return (
    <>
      <div role="alert">
        <NothingSent />
        <h1>{title}</h1>
        {body ? <p>{body}</p> : null}
        {plan.showsEnteredName && enteredName ? <p>{t('reject.NAME_MISMATCH.entered', { name: enteredName })}</p> : null}
      </div>
      <Actions plan={plan} props={props} />
    </>
  );
}

/** A new device is cooling off: only the time payments open again, from the closed payment (#639). No time when it cannot be read. */
function CoolingOff(props: RefusalProps & { plan: RefusalPlan }) {
  const { plan, paymentId } = props;
  const read = useQuery({
    queryKey: ['payment', paymentId, 'opens-at'],
    gcTime: 0,
    staleTime: Infinity, // a time once read stays on the screen
    enabled: !!paymentId,
    queryFn: ({ signal }) => closedPayment(paymentId ?? '', signal).then((payment) => payment?.opensAt ?? null),
  });
  const at = read.data ? formatInstant(read.data) : null;
  return (
    <>
      <div role="alert">
        <NothingSent />
        <h1>{t('cool.title')}</h1>
        <p className="reset">
          <Icon name="clock" />
          <span>{at ? t('cool.body', { at }) : t('cool.bodyNoTime')}</span>
        </p>
      </div>
      <Actions plan={plan} props={props} />
    </>
  );
}

/** Over the limit for one payment. The day has nothing to do with it: no gauge and no midnight, only the most that can go. */
function OverOnePayment(props: RefusalProps & { plan: RefusalPlan }) {
  const { rejection, amount, plan } = props;
  const most = rejection?.limit ? canSend(rejection.limit) : null;
  return (
    <>
      <div role="alert">
        <NothingSent />
        <h1>{titleOf(plan, amount, props.typeName)}</h1>
        {most ? (
          <p>
            {t('limit.one.before')}
            <b>{formatMoneyShort(most)}</b>
            {t('limit.one.after')}
          </p>
        ) : null}
      </div>
      <Actions plan={plan} props={props} remaining={most} />
    </>
  );
}

/** The limit for one payment is zero: no amount would go, so the asked amount is not what to talk about. */
function LimitZero(props: RefusalProps & { plan: RefusalPlan }) {
  const { typeName: type } = props;
  const zero = props.rejection?.limit?.sendable;
  return (
    <>
      <div role="alert">
        <NothingSent />
        <h1>{t('limit.zero.title')}</h1>
        {zero ? <p>{type ? t('limit.zero.bodyNamed', { type, limit: formatMoneyShort(zero) }) : t('limit.zero.body', { limit: formatMoneyShort(zero) })}</p> : null}
      </div>
      <Actions plan={props.plan} props={props} />
    </>
  );
}

function OverLimit(props: RefusalProps & { plan: RefusalPlan }) {
  const { rejection, amount, toName, typeName: type, plan } = props;
  const limit = rejection?.limit ?? null;
  const asked = amount ? formatMoneyShort(amount) : null;
  const remaining = limit ? canSend(limit) : null;
  return (
    <>
      <div role="alert">
        <NothingSent />
        <h1>{!asked ? t('limit.titleNoAmount') : type ? t('limit.titleNamed', { amount: asked, type }) : t('limit.title', { amount: asked })}</h1>
        <p>{lead(limit, remaining, toName)}</p>
      </div>
      {limit && asked ? <Gauge limit={limit} asked={asked} /> : null}
      <p className="reset">
        <Icon name="clock" />
        <span>{limit ? resetLine(limit) : t('limit.reset')}</span>
      </p>
      <Actions plan={plan} props={props} remaining={remaining} />
    </>
  );
}

function lead(limit: DailyLimit | null, remaining: Money | null, toName: string) {
  if (remaining) {
    return (
      <>
        {t('limit.canStill.before')}
        <b>{formatMoneyShort(remaining)}</b>
        {t('limit.canStill.after', { name: toName })}
      </>
    );
  }
  if (limit) return t('limit.usedUp');
  return t('reject.LIMIT_EXCEEDED.body');
}

function resetLine(limit: DailyLimit) {
  const { hours, minutes } = untilParts(new Date(limit.resetsAt), now());
  const span = hours === 0 ? t('limit.in.m', { m: String(minutes) }) : minutes === 0 ? t('limit.in.h', { h: String(hours) }) : t('limit.in.hm', { h: String(hours), m: String(minutes) });
  return (
    <>
      {t('limit.resetIn')}
      <b>{span}</b>.
    </>
  );
}

/** Sent today, what is left, and the asked amount running past the limit. Numbers are in the labels; the bar is a picture of them. */
function Gauge({ limit, asked }: { limit: DailyLimit; asked: string }) {
  const used = sharePercent(limit.usedToday, limit.daily);
  const left = sharePercent(limit.remaining, limit.daily);
  return (
    <div className="gauge">
      <div className="gwrap" aria-hidden="true">
        <div className="gbar">
          <span className="gsent" style={{ width: `${used}%` }} />
          <span className="gleft" style={{ width: `${left}%` }} />
          <span className="gtick" />
          <span className="gover" />
          <span className="gask">{t('limit.asked', { amount: asked })}</span>
        </div>
      </div>
      <dl className="glabels gwrap">
        <div>
          <dt>{t('limit.sentToday')}</dt>
          <dd>{formatMoneyShort(limit.usedToday)}</dd>
        </div>
        <div>
          <dt>{t('limit.left')}</dt>
          <dd>{formatMoneyShort(limit.remaining)}</dd>
        </div>
        <div className="r">
          <dt>{t('limit.daily')}</dt>
          <dd>{formatMoneyShort(limit.daily)}</dd>
        </div>
      </dl>
    </div>
  );
}
