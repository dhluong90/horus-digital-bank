import { HarbourScene } from '../../components/Harbour';
import { Icon } from '../../components/Icon';
import { t } from '../../i18n';
import { formatMoneyShort, sharePercent, toAmountInput, type Money } from '../../money';
import { LockedRefusal } from '../moneylock/LockedRefusal';
import { now, untilParts } from '../../clock';
import type { DailyLimit } from '../../api/types';
import type { Rejection } from './flow';

/** The reason code of a payment refused because active Money Locks hold the money (payments-bff contract: `reasonCode`). */
const FUNDS_LOCKED = 'FUNDS_LOCKED';
/** A single payment above the per-payment limit (payments-bff contract: `reasonCode`, a string). */
const KNOWN_REJECTIONS = ['LIMIT_EXCEEDED', 'FUNDS_LOCKED', 'PER_PAYMENT_LIMIT_EXCEEDED', 'INSUFFICIENT_FUNDS', 'PAYMENT_BLOCKED'] as const;
type KnownRejection = (typeof KNOWN_REJECTIONS)[number];
const isKnown = (code: string | null): code is KnownRejection => KNOWN_REJECTIONS.some((c) => c === code);

interface Props {
  rejection: Rejection | null;
  amount: Money | null;
  /** Name of the account the money was going to. */
  toName: string;
  onSend: (amountText: string) => void;
  onChange: () => void;
  onExit: () => void;
  /** Opens Money Lock from the refusal about locked money. */
  onOpenMoneyLock?: () => void;
}

/** A payment the bank refused. Calm, specific, and always with a next step. */
export function RejectedStep(props: Props) {
  const code = props.rejection?.code ?? null;
  return (
    <div className="view result">
      <HarbourScene className="scene" viewBox="140 150 250 160" align="xMidYMid slice" />
      <button type="button" className="back" onClick={props.onExit} aria-label={t('common.back')}>
        <Icon name="back" />
      </button>
      <div className="lsheet">
        {code === 'LIMIT_EXCEEDED' ? (
          <OverLimit {...props} />
        ) : code === FUNDS_LOCKED && props.onOpenMoneyLock ? (
          <LockedRefusal message={props.rejection?.message ?? null} onChange={props.onChange} onOpenMoneyLock={props.onOpenMoneyLock} />
        ) : (
          <Refused code={code} {...props} />
        )}
      </div>
    </div>
  );
}

function Kicker() {
  return (
    <p className="notmoved">
      <span className="dot" aria-hidden="true" />
      {t('reject.kicker')}
    </p>
  );
}

function Footer({ onChange, onExit }: Pick<Props, 'onChange' | 'onExit'>) {
  return (
    <div className="foot">
      <button type="button" className="link" onClick={onChange}>
        {t('reject.change')}
      </button>
      <button type="button" className="link" onClick={onExit}>
        {t('reject.close')}
      </button>
    </div>
  );
}

function Refused({ code, rejection, amount, onChange, onExit }: Props & { code: string | null }) {
  const known = isKnown(code) ? code : null;
  const title =
    known === 'PER_PAYMENT_LIMIT_EXCEEDED' && amount
      ? t('reject.PER_PAYMENT_LIMIT_EXCEEDED.titleAmount', {
          amount: formatMoneyShort(amount),
        })
      : t(known ? (`reject.${known}.title` as const) : 'reject.default.title');
  return (
    <>
      <div role="alert">
        <Kicker />
        <h1>{title}</h1>
        <p>{rejection?.message ?? t(known ? (`reject.${known}.body` as const) : 'reject.default.body')}</p>
      </div>
      <div className="opts">
        {known === 'PAYMENT_BLOCKED' ? (
          // A new amount would be refused again: home is the only way on.
          <button type="button" className="btn primary" onClick={onExit}>
            {t('reject.close')}
          </button>
        ) : (
          <>
            <button type="button" className="btn primary" onClick={onChange}>
              {t('reject.change')}
            </button>
            <button type="button" className="btn quiet" onClick={onExit}>
              {t('reject.close')}
            </button>
          </>
        )}
      </div>
    </>
  );
}

function OverLimit({ rejection, amount, toName, onSend, onChange, onExit }: Props) {
  const limit = rejection?.limit ?? null;
  const asked = amount ? formatMoneyShort(amount) : null;
  const remaining = limit && limit.remaining.amountMinor > 0 ? limit.remaining : null;
  return (
    <>
      <div role="alert">
        <Kicker />
        <h1>{asked ? t('limit.title', { amount: asked }) : t('limit.titleNoAmount')}</h1>
        <p>{lead(limit, remaining, toName, rejection?.message ?? null)}</p>
      </div>
      {limit && asked ? <Gauge limit={limit} asked={asked} /> : null}
      <p className="reset">
        <Icon name="clock" />
        <span>{limit ? resetLine(limit) : t('limit.reset')}</span>
      </p>
      <div className="opts">
        {remaining ? (
          <button type="button" className="btn primary" onClick={() => onSend(toAmountInput(remaining))}>
            {t('limit.sendNow', { amount: formatMoneyShort(remaining) })}
          </button>
        ) : null}
        <Footer onChange={onChange} onExit={onExit} />
      </div>
    </>
  );
}

function lead(limit: DailyLimit | null, remaining: Money | null, toName: string, serverMessage: string | null) {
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
  return serverMessage ?? t('reject.LIMIT_EXCEEDED.body');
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
