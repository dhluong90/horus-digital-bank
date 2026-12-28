import { StaleNote } from '../../components/StaleNote';
import { useEffect, useRef, useState } from 'react';
import { ApiError } from '../../api/client';
import { useAddPayee, useBanks, useDeletePayee, usePayees, useRenamePayee, type Guarded } from '../../api/payeesApi';
import type { Participant, Payee } from '../../api/types';
import { AppBar, Dock, ErrorBanner } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { NoticeView } from '../../components/NoticeView';
import { t, type MessageKey } from '../../i18n';
import { FailureLine } from '../payacct/FailureLine';
import { noticeFor } from '../payacct/problems';
import { useAttempt } from '../payacct/useAttempt';
import { ConfirmItsYou } from '../stepup/ConfirmItsYou';

type View =
  | { name: 'list'; saved?: MessageKey }
  | { name: 'add' }
  | { name: 'detail'; payee: Payee; saved?: MessageKey }
  | { name: 'rename'; payee: Payee }
  | { name: 'delete'; payee: Payee };

/** What a guarded write needs after the server said "confirm it's you". */
interface Pending {
  doing: 'save' | 'change';
  action: string;
  binding: Record<string, string>;
  run: (token: string, key: string) => Promise<void>;
  back: View;
}

interface Props {
  onPay: (payee: Payee) => void;
  /** True while a screen other than the list is open, so the app can hide its tab bar. */
  onSubview: (open: boolean) => void;
}

const initials = (name: string) =>
  name
    .trim()
    .split(/\s+/)
    .slice(0, 2)
    .map((w) => w.charAt(0).toUpperCase())
    .join('');

function subtitle(p: Payee, banks: Participant[] | undefined): string {
  if (p.proxyType) return t('payees.proxy', { value: p.proxyValue ?? '' });
  const bank = banks?.find((b) => b.bankCode === p.bankCode)?.bankName ?? p.bankCode ?? '';
  return t('payees.bankAccount', { bank, last: (p.accountId ?? '').slice(-4) });
}

export function Payees(props: Props) {
  // The region is on the page before any text goes into it and stays through every screen, so a screen reader hears what arrives.
  const [said, setSaid] = useState('');
  return (
    <>
      <div className="sr-only" role="status">
        {said}
      </div>
      <PayeeScreens {...props} onSaid={setSaid} />
    </>
  );
}

/** What happened, said calmly under the title; the screen reader hears it from the region above. */
function Saved({ words }: { words: MessageKey }) {
  return (
    <p className="sline" style={{ marginBottom: 12 }} aria-hidden="true">
      <Icon name="check" />
      <span>{t(words)}</span>
    </p>
  );
}

function PayeeScreens({ onPay, onSubview, onSaid }: Props & { onSaid: (text: string) => void }) {
  const [view, setView] = useState<View>({ name: 'list' });
  const saidNow = (view.name === 'list' || view.name === 'detail') && view.saved ? t(view.saved) : '';
  useEffect(() => {
    onSaid(saidNow);
  }, [saidNow, onSaid]);
  const [pending, setPending] = useState<Pending | null>(null);
  const open = view.name !== 'list' || pending !== null;
  useEffect(() => {
    onSubview(open);
    return () => onSubview(false);
  }, [open, onSubview]);
  const payees = usePayees();
  const banks = useBanks();

  if (pending) {
    return (
      <ConfirmItsYou
        action={pending.action}
        binding={pending.binding}
        doing={pending.doing}
        onToken={async (token, key) => {
          await pending.run(token, key);
          setPending(null);
        }}
        onCancel={() => {
          setView(pending.back);
          setPending(null);
        }}
      />
    );
  }

  switch (view.name) {
    case 'add':
      return <AddPayee banks={banks.data ?? []} onBack={() => setView({ name: 'list' })} onSaved={() => setView({ name: 'list', saved: 'payees.saved' })} onNeedStepUp={setPending} />;
    case 'detail':
      return (
        <Detail
          payee={view.payee}
          saved={view.saved}
          subtitle={subtitle(view.payee, banks.data)}
          onBack={() => setView({ name: 'list' })}
          onPay={() => onPay(view.payee)}
          onRename={() => setView({ name: 'rename', payee: view.payee })}
          onDelete={() => setView({ name: 'delete', payee: view.payee })}
        />
      );
    case 'rename':
      return <Rename payee={view.payee} onBack={() => setView({ name: 'detail', payee: view.payee })} onDone={(p) => setView({ name: 'detail', payee: p, saved: 'payees.nameSaved' })} onNeedStepUp={setPending} />;
    case 'delete':
      return <Delete payee={view.payee} onBack={() => setView({ name: 'detail', payee: view.payee })} onDone={() => setView({ name: 'list', saved: 'payees.deleted' })} onNeedStepUp={setPending} />;
    case 'list':
      break;
  }

  return (
    <>
      <AppBar root title={t('payees.title')} />
      <div className="content listpad">
        {view.name === 'list' && view.saved ? <Saved words={view.saved} /> : null}
        <StaleNote of={[payees]} />
        {payees.isPending ? (
          <div role="status" aria-label={t('common.loading')}>
            <div className="skeleton skelrow" />
            <div className="skeleton skelrow" />
            <div className="skeleton skelrow" />
          </div>
        ) : !payees.data ? (
          <>
            <ErrorBanner>{t('payees.loadError')}</ErrorBanner>
            <button type="button" className="btn quiet" onClick={() => void payees.refetch()}>
              {t('common.retry')}
            </button>
          </>
        ) : payees.data.length === 0 ? (
          <div className="emptybox">
            <h2>{t('payees.empty')}</h2>
            <p>{t('payees.emptyBody')}</p>
          </div>
        ) : (
          <ul className="panelcard" aria-label={t('payees.title')}>
            {payees.data.map((p) => (
              <li key={p.payeeId}>
                <button type="button" className="lrow payeerow" onClick={() => setView({ name: 'detail', payee: p })}>
                  <span className="tx">
                    <b>{p.name}</b>
                    <span>{subtitle(p, banks.data)}</span>
                    {p.newPayee ? <span className="cap">{t('payees.newCaption')}</span> : null}
                  </span>
                  <Icon name="chev" />
                </button>
              </li>
            ))}
          </ul>
        )}
      </div>
      <Dock>
        <button type="button" className="btn primary" onClick={() => setView({ name: 'add' })}>
          {t('payees.add')}
        </button>
      </Dock>
    </>
  );
}

function Detail(props: { payee: Payee; saved?: MessageKey | undefined; subtitle: string; onBack: () => void; onPay: () => void; onRename: () => void; onDelete: () => void }) {
  const { payee } = props;
  return (
    <div className="view">
      <AppBar title={t('tab.payees')} onBack={props.onBack} />
      <div className="content">
        <div className="payeehead">
          <div className="av" aria-hidden="true">
            {initials(payee.name)}
          </div>
          <h2>{payee.name}</h2>
          {props.saved ? <Saved words={props.saved} /> : null}
          <p>{props.subtitle}</p>
          {payee.newPayee ? <p>{t('payees.newCaption')}</p> : null}
        </div>
      </div>
      <Dock>
        <button type="button" className="btn primary" onClick={props.onPay}>
          {t('payees.pay')}
        </button>
        <button type="button" className="btn outline" onClick={props.onRename}>
          {t('payees.rename')}
        </button>
        <button type="button" className="btn dangerquiet" onClick={props.onDelete}>
          {t('payees.delete')}
        </button>
      </Dock>
    </div>
  );
}

/** Runs a guarded write. The first call goes without a token; if the server wants a step-up, the screen asks and runs it again. */
function useGuarded<I, R>(
  mutate: (g: Guarded<I>) => Promise<R>,
  step: (input: I, run: (token: string, key: string) => Promise<void>) => void,
  done: (r: R) => void,
  failed: MessageKey,
  doing: Pending['doing'],
) {
  const [busy, setBusy] = useState(false);
  const attempt = useAttempt(doing);
  // The same details tried again carry the same key; other details are another request.
  const first = useRef({ details: '', key: '' });
  const run = async (input: I) => {
    setBusy(true);
    const details = JSON.stringify(input);
    if (details !== first.current.details) {
      first.current = { details, key: crypto.randomUUID() };
      attempt.fresh();
    }
    attempt.clear();
    try {
      done(await mutate({ input, idempotencyKey: first.current.key }));
    } catch (e) {
      if (e instanceof ApiError && e.code === 'STEP_UP_REQUIRED') {
        step(input, async (token, key) => {
          done(await mutate({ input, idempotencyKey: key, stepUpToken: token }));
        });
      } else {
        attempt.fail(e, refusal(e) ?? t(failed));
      }
    } finally {
      setBusy(false);
    }
  };
  return { run, notice: attempt.notice, busy: busy || attempt.waiting, working: busy };
}

/** What the customer can do about a refusal, where it is known. */
function refusal(e: unknown): string | null {
  if (e instanceof ApiError) {
    if (e.code === 'PAYEE_EXISTS') return t('payees.exists');
    if (e.code === 'PAYEE_LIMIT_REACHED') return t('payees.limit');
    if (e.code === 'PAYEE_NOT_FOUND') return t('payees.gone');
    if (e.code === 'PROXY_NOT_FOUND') return noticeFor(e, 'save').title;
  }
  return null;
}

function AddPayee(props: { banks: Participant[]; onBack: () => void; onSaved: () => void; onNeedStepUp: (p: Pending) => void }) {
  const [name, setName] = useState('');
  const [bank, setBank] = useState<Participant | null>(null);
  const [number, setNumber] = useState('');
  const [choosing, setChoosing] = useState(false);
  const add = useAddPayee();
  const guarded = useGuarded(
    (g: Guarded<{ name: string; accountNumber: string; bankCode: string }>) => add.mutateAsync(g),
    (input, run) =>
      props.onNeedStepUp({
        doing: 'save',
        action: 'PAYEE_ADD',
        binding: { payeeType: 'ACCOUNT', payeeRef: `${input.bankCode}:${input.accountNumber}` },
        run,
        back: { name: 'add' },
      }),
    () => props.onSaved(),
    'payees.fail',
    'save',
  );

  if (choosing) {
    return (
      <div className="view">
        <AppBar title={t('acct.chooseBank')} onBack={() => setChoosing(false)} />
        <div className="content listpad">
          <ul className="panelcard" aria-label={t('acct.chooseBank')}>
            {props.banks.map((b) => (
              <li key={b.bankCode}>
                <button
                  type="button"
                  className="lrow"
                  aria-pressed={bank?.bankCode === b.bankCode}
                  onClick={() => {
                    setBank(b);
                    setChoosing(false);
                  }}
                >
                  <span className="tx">
                    <b>{b.bankName}</b>
                  </span>
                  <span className={bank?.bankCode === b.bankCode ? 'radio on' : 'radio'}>{bank?.bankCode === b.bankCode ? <Icon name="check" /> : null}</span>
                </button>
              </li>
            ))}
          </ul>
        </div>
      </div>
    );
  }

  const ready = name.trim() !== '' && !!bank && number.trim() !== '';
  return (
    <div className="view">
      <AppBar title={t('payees.add')} onBack={props.onBack} />
      <div className="content">
        <label className="caps fieldlbl" htmlFor="payee-name">
          {t('payees.name')}
        </label>
        <div className="field">
          <input id="payee-name" placeholder={t('payees.namePh')} maxLength={140} autoComplete="off" value={name} onChange={(e) => setName(e.target.value)} />
        </div>
        <div className="caps fieldlbl">{t('acct.bank')}</div>
        <button type="button" className="acct bankbtn" onClick={() => setChoosing(true)}>
          <span>
            <div className="n">{bank ? bank.bankName : t('acct.chooseBank')}</div>
          </span>
          <Icon name="chev" />
        </button>
        <label className="caps fieldlbl" htmlFor="payee-number">
          {t('acct.number')}
        </label>
        <div className="field">
          <input id="payee-number" placeholder={bank ? t('acct.numberPh', { min: String(bank.minLength), max: String(bank.maxLength) }) : t('acct.numberPhNoBank')} inputMode="numeric" autoComplete="off" value={number} onChange={(e) => setNumber(e.target.value)} />
        </div>
        <FailureLine notice={guarded.notice} />
      </div>
      <Dock>
        <button
          type="button"
          className="btn primary"
          disabled={!ready || guarded.busy}
          onClick={() => bank && void guarded.run({ name: name.trim(), accountNumber: number.trim(), bankCode: bank.bankCode })}
        >
          {guarded.working ? t('payees.saving') : t('payees.save')}
        </button>
      </Dock>
    </div>
  );
}

function Rename(props: { payee: Payee; onBack: () => void; onDone: (p: Payee) => void; onNeedStepUp: (p: Pending) => void }) {
  const [name, setName] = useState(props.payee.name);
  const rename = useRenamePayee();
  const guarded = useGuarded(
    (g: Guarded<{ payeeId: string; name: string }>) => rename.mutateAsync(g),
    (input, run) =>
      props.onNeedStepUp({
        doing: 'save',
        action: 'PAYEE_RENAME',
        binding: { payeeId: input.payeeId, name: input.name },
        run,
        back: { name: 'rename', payee: props.payee },
      }),
    (p) => props.onDone(p),
    'payees.renameFail',
    'save',
  );
  const changed = name.trim() !== '' && name.trim() !== props.payee.name;
  return (
    <div className="view">
      <AppBar title={t('payees.renameTitle')} onBack={props.onBack} />
      <div className="content">
        <label className="caps fieldlbl" htmlFor="payee-rename">
          {t('payees.name')}
        </label>
        <div className="field">
          <input id="payee-rename" maxLength={140} autoComplete="off" value={name} onChange={(e) => setName(e.target.value)} />
        </div>
        <p className="hint">{t('payees.nameHint')}</p>
        <FailureLine notice={guarded.notice} />
      </div>
      <Dock>
        <button type="button" className="btn primary" disabled={!changed || guarded.busy} onClick={() => void guarded.run({ payeeId: props.payee.payeeId, name: name.trim() })}>
          {guarded.working ? t('payees.saving') : t('payees.renameSave')}
        </button>
      </Dock>
    </div>
  );
}

function Delete(props: { payee: Payee; onBack: () => void; onDone: () => void; onNeedStepUp: (p: Pending) => void }) {
  const del = useDeletePayee();
  const guarded = useGuarded(
    (g: Guarded<{ payeeId: string }>) => del.mutateAsync(g),
    (input, run) =>
      props.onNeedStepUp({
        doing: 'change',
        action: 'PAYEE_DELETE',
        binding: { payeeId: input.payeeId },
        run,
        back: { name: 'delete', payee: props.payee },
      }),
    () => props.onDone(),
    'payees.deleteFail',
    'change',
  );
  if (guarded.notice) {
    return (
      <NoticeView
        title={guarded.notice.title || t('payees.deleteFailTitle')}
        body={guarded.notice.body}
        tone="wait"
        primary={{ label: t('common.retry'), disabled: guarded.busy, onClick: () => void guarded.run({ payeeId: props.payee.payeeId }) }}
        secondary={{ label: t('payees.keep'), onClick: props.onBack }}
      />
    );
  }
  return (
    <div className="view">
      <AppBar title={t('payees.deleteTitle')} onBack={props.onBack} />
      <div className="content">
        <div className="payeehead">
          <h2>{props.payee.name}</h2>
          <p>{t('payees.deleteBody', { name: props.payee.name })}</p>
        </div>
      </div>
      <Dock>
        <button type="button" className="btn danger" disabled={guarded.busy} onClick={() => void guarded.run({ payeeId: props.payee.payeeId })}>
          {guarded.working ? t('payees.saving') : t('payees.deleteConfirm')}
        </button>
        <button type="button" className="btn quiet" onClick={props.onBack}>
          {t('payees.keep')}
        </button>
      </Dock>
    </div>
  );
}
