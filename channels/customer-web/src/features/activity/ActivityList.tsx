import { StaleNote } from '../../components/StaleNote';
import { useState } from 'react';
import type { ActEntry, ActPayment } from '../../api/activityApi';
import { useAccountActivity } from '../../api/activityApi';
import type { Account, HeldPayment } from '../../api/types';
import type { ToConfirm } from '../../api/toConfirm';
import { AppBar } from '../../components/Chrome';
import { Icon, type IconName } from '../../components/Icon';
import { formatMoney } from '../../money';
import { t } from '../../i18n';
import { routeOfType } from '../overseas/logic';
import { WaitingRows, WaitingStale } from '../confirm/Waiting';
import { HeldRow } from '../hold/Held';
import { AccountSheet } from './AccountSheet';
import { entryWithOwnName, withOwnAccountName } from './ownTransfer';
import { isNotSent, entryInstant, groupByDay, linesOf, methodLabel, rowClock, signed } from './format';

export type Opened = { kind: 'payment'; paymentId: string } | { kind: 'entry'; accountId: string; reference: string };

interface Props {
  accounts: Account[];
  held: HeldPayment[];
  heldLoading: boolean;
  toConfirm: ToConfirm[];
  /** The list of payments that wait could not be read again. */
  waitingStale: boolean;
  onOpen: (target: Opened) => void;
}

/** Screens 25 to 29, 31 to 33: one account's activity, 20 entries a page, picked with the selector. */
export function ActivityList({ accounts, held, heldLoading, toConfirm, waitingStale, onOpen }: Props) {
  const main = accounts[0];
  const [accountId, setAccountId] = useState<string | undefined>(
    // Where the soonest payment to confirm is, if any: the banner on Home leads here.
    () => accounts.find((a) => a.accountId === toConfirm.find((p) => !p.timedOut)?.fromAccountId)?.accountId ?? main?.accountId,
  );
  const [picking, setPicking] = useState(false);
  const selected = accounts.find((a) => a.accountId === (accountId ?? main?.accountId)) ?? main;
  /** Under its own account; one from an account that is not listed shows under the main one, so none is lost. */
  const accountOf = (p: ToConfirm) => (accounts.some((a) => a.accountId === p.fromAccountId) ? p.fromAccountId : main?.accountId);
  const elsewhere = accounts.flatMap((a) => {
    const n = a.accountId === selected?.accountId ? 0 : toConfirm.filter((p) => !p.timedOut && accountOf(p) === a.accountId).length;
    return n > 0 ? [{ account: a, n }] : [];
  });
  return (
    <>
      <AppBar root title={t('activity.heading')} />
      <div className="content">
        {selected ? (
          accounts.length > 1 ? (
            <button type="button" className="accsel" aria-haspopup="dialog" aria-label={t('activity.account.label', { name: `${selected.name} ${selected.maskedNumber}` })} onClick={() => setPicking(true)}>
              <span className="tx">
                <b>
                  {selected.name} ••• {selected.maskedNumber}
                </b>
                <span>{selected.accountId === main?.accountId ? t('activity.account.main') : formatMoney(selected.balance)}</span>
              </span>
              <Icon name="updown" />
            </button>
          ) : (
            <p className="act-one">
              {selected.name} ••• {selected.maskedNumber}
            </p>
          )
        ) : null}
        {elsewhere.map(({ account, n }) => (
          <button key={account.accountId} type="button" className="link" onClick={() => setAccountId(account.accountId)}>
            {t(n === 1 ? 'waiting.other.one' : 'waiting.other', { n: String(n), name: account.name })}
          </button>
        ))}
        {selected ? <Body key={selected.accountId} accountId={selected.accountId} accounts={accounts} held={selected.accountId === main?.accountId ? held : []} heldLoading={heldLoading} waitingStale={waitingStale} toConfirm={toConfirm.filter((p) => accountOf(p) === selected.accountId)} onOpen={onOpen} /> : null}
      </div>
      {picking && selected ? (
        <AccountSheet
          accounts={accounts}
          selectedId={selected.accountId}
          onPick={(id) => {
            setAccountId(id);
            setPicking(false);
          }}
          onClose={() => setPicking(false)}
        />
      ) : null}
    </>
  );
}

/** One line at most: when nothing could be refreshed, the general one says it all. */
const Notes = ({ of, waitingStale }: { of: { isError: boolean; data: unknown }; waitingStale: boolean }) => (of.isError ? <StaleNote of={[of]} /> : <WaitingStale stale={waitingStale} />);

function Body({ accountId, accounts, held, heldLoading, toConfirm, waitingStale, onOpen }: { accountId: string; accounts: Account[]; held: HeldPayment[]; heldLoading: boolean; toConfirm: ToConfirm[]; waitingStale: boolean; onOpen: Props['onOpen'] }) {
  const q = useAccountActivity(accountId);
  if (q.isPending) {
    return (
      <div role="status" aria-label={t('common.loading')}>
        {[0, 1, 2, 3].map((i) => (
          <div key={i} className="skelrow" />
        ))}
      </div>
    );
  }
  if (q.data === undefined) {
    return (
      <div className="emptyst" role="alert">
        <h2>{t('activity.error.title')}</h2>
        <p>{t('activity.error.body')}</p>
        <button type="button" className="btn outline small" onClick={() => void q.refetch()} style={{ marginTop: 16 }}>
          {t('common.retry')}
        </button>
      </div>
    );
  }
  const pages = q.data.pages;
  const entries = pages.flatMap((p) => p.entries).map((e) => entryWithOwnName(e, accountId, accounts));
  const inProgress = (pages[0]?.inProgress ?? []).map((p) => withOwnAccountName(p, accountId, accounts));
  // Told once: a payment shown by its entry, on its way or waiting for the customer is not listed again as not sent.
  const told = new Set([...entries.flatMap((e) => (e.payment ? [e.payment.paymentId] : [])), ...[...inProgress, ...held, ...toConfirm].map((p) => p.paymentId)]);
  const notSent = pages
    .flatMap((p) => p.notSent)
    .filter((n) => !told.has(n.payment.paymentId) && told.add(n.payment.paymentId))
    .map((n) => ({ ...n, payment: withOwnAccountName(n.payment, accountId, accounts) }));
  const groups = groupByDay(linesOf(entries, notSent));
  const nothing = groups.length === 0 && !q.hasNextPage && inProgress.length === 0 && held.length === 0 && toConfirm.length === 0;
  if (nothing) {
    if (q.isError || waitingStale) return <Notes of={q} waitingStale={waitingStale} />;
    return heldLoading ? null : (
      <div className="emptyst">
        <h2>{t('activity.empty.title')}</h2>
        <p>{t('activity.empty.body')}</p>
      </div>
    );
  }
  return (
    <>
      <Notes of={q} waitingStale={waitingStale} />
      <WaitingRows payments={toConfirm} onOpen={(paymentId) => onOpen({ kind: 'payment', paymentId })} />
      {inProgress.length > 0 || held.length > 0 ? (
        <section aria-labelledby="act-progress">
          <h2 id="act-progress" className="sec-h">
            {t('activity.inProgress')}
          </h2>
          <ul className="rows">
            {held.map((h) => (
              <HeldRow key={h.paymentId} payment={h} onOpen={() => onOpen({ kind: 'payment', paymentId: h.paymentId })} />
            ))}
            {inProgress.map((p) => (
              <ProgressRow key={p.paymentId} payment={p} onOpen={() => onOpen({ kind: 'payment', paymentId: p.paymentId })} />
            ))}
          </ul>
        </section>
      ) : null}
      {groups.map((g) => (
        <section key={g.label} aria-label={g.label}>
          <h2 className="sec-h">{g.label}</h2>
          <ul className="rows">
            {g.lines.map((l) =>
              'entry' in l ? (
                <EntryRow key={l.entry.entryId} entry={l.entry} accountId={accountId} onOpen={onOpen} />
              ) : (
                <ProgressRow key={l.notSent.paymentId} payment={l.notSent} at={l.at} onOpen={() => onOpen({ kind: 'payment', paymentId: l.notSent.paymentId })} />
              ),
            )}
          </ul>
        </section>
      ))}
      {q.hasNextPage ? (
        <button type="button" className="link more" disabled={q.isFetchingNextPage} onClick={() => void q.fetchNextPage()}>
          {q.isFetchingNextPage ? t('activity.earlierWorking') : t('activity.earlier')}
        </button>
      ) : null}
    </>
  );
}

/** "what · time" on one line: a long "what" is cut with an ellipsis, so the dot and the time never part or sit alone. */
function RowLine({ what, time }: { what: string; time: string }) {
  return (
    <span className="s ln">
      <span className="w">{what}</span> <span className="tm">{t('activity.line.time', { time })}</span>
    </span>
  );
}

/** A payment still on its way, or one that was not sent: the server's words for where it stands, plain text under the name. */
function ProgressRow({ payment, at = payment.createdAt, onOpen }: { payment: ActPayment; at?: string | undefined; onOpen: () => void }) {
  const over = isNotSent(payment.status);
  const out = payment.amount && !over ? { currency: payment.amount.currency, amountMinor: -Math.abs(payment.amount.amountMinor) } : payment.amount;
  const abroad = routeOfType(payment.paymentType) !== null;
  return (
    <li className="row act-li">
      <button type="button" className="rowbtn" onClick={onOpen}>
        <span className={over ? 'ic-arch' : 'ic-arch tone-wait'}>
          <Icon name={over ? 'info' : abroad ? 'plane' : 'clock'} />
        </span>
        <span className="m">
          <span className="t">{payment.payeeName ?? methodLabel(payment)}</span>
          <RowLine what={payment.progress.headline || methodLabel(payment)} time={rowClock(at)} />
        </span>
        <span className="v">{out ? formatMoney(out) : ''}</span>
      </button>
    </li>
  );
}

function iconOf(e: ActEntry): { icon: IconName; tone: string } {
  if (e.payment && /BILL/.test(e.payment.paymentType ?? '')) return { icon: 'bill', tone: 'tone-bill' };
  if (e.direction === 'DEBIT' && routeOfType(e.payment?.paymentType)) return { icon: 'plane', tone: 'tone-out' };
  if (e.direction === 'CREDIT') return { icon: e.payment ? 'undo' : 'down', tone: 'tone-in' };
  return e.payment ? { icon: 'send', tone: 'tone-out' } : { icon: 'bank', tone: 'tone-bank' };
}

function EntryRow({ entry, accountId, onOpen }: { entry: ActEntry; accountId: string; onOpen: Props['onOpen'] }) {
  const { icon, tone } = iconOf(entry);
  const p = entry.payment;
  const abroad = p !== undefined && routeOfType(p.paymentType) !== null;
  // A payment without a payee name reads as its type: the core's text for it is not for a customer.
  const name = p?.payeeName ?? entry.counterpartyNameMasked ?? (p ? methodLabel(p) : undefined) ?? entry.description ?? t('activity.bank');
  const what = p ? methodLabel(p) : entry.counterpartyNameMasked && entry.description ? entry.description : t(entry.direction === 'CREDIT' ? 'activity.in' : 'activity.out');
  // The type is already the name: the time alone, and for a payment abroad how far it got, in the bank's words.
  const sub = name !== what ? what : abroad ? p?.progress.headline : undefined;
  const open = () => {
    if (p) onOpen({ kind: 'payment', paymentId: p.paymentId });
    else if (entry.reference) onOpen({ kind: 'entry', accountId, reference: entry.reference });
  };
  const openable = Boolean(p || entry.reference);
  const inner = (
    <>
      <span className={`ic-arch ${tone}`}>
        <Icon name={icon} />
      </span>
      <span className="m">
        <span className="t">{name}</span>
        {sub ? <RowLine what={sub} time={rowClock(entryInstant(entry))} /> : <span className="s">{rowClock(entryInstant(entry))}</span>}
      </span>
      <span className={entry.direction === 'CREDIT' ? 'v in' : 'v'}>{signed(entry.amount, entry.direction)}</span>
    </>
  );
  return (
    <li className="row act-li">
      {openable ? (
        <button type="button" className="rowbtn" onClick={open}>
          {inner}
        </button>
      ) : (
        <div className="rowbtn">{inner}</div>
      )}
    </li>
  );
}

