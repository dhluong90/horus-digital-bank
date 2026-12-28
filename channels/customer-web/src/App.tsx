import { useEffect, useState } from 'react';
import { QueryClientProvider, useQueryClient } from '@tanstack/react-query';
import { useSession } from './session';
import { signOut, useHome } from './api/queries';
import { AppBar, TabBar, type Tab } from './components/Chrome';
import { NoticeView } from './components/NoticeView';
import { SignIn } from './features/auth/SignIn';
import { HomeScreen, type QuickAction } from './features/home/Home';
import { usePayMethods } from './api/methodsApi';
import { addedTypeOf, PayHub, type HubAction } from './features/pay/PayHub';
import { PayAccount } from './features/payacct/PayAccount';
import { Payees } from './features/payees/Payees';
import type { Payee } from './api/types';
import { PayProxy } from './features/paynow/PayProxy';
import { Receive } from './features/paynow/Receive';
import { MoneyLock } from './features/moneylock/MoneyLock';
import { Limits } from './features/limits/Limits';
import { PayBill } from './features/bills/PayBill';
import { Upcoming } from './features/schedule/Upcoming';
import { DirectDebits } from './features/giro/DirectDebits';
import { useDirectDebits } from './api/giroApi';
import type { Account } from './api/types';
import { useOpenOrder } from './features/checking/useOpenOrder';
import { Overseas } from './features/overseas/Overseas';
import { TransferFlow } from './features/transfer/TransferFlow';
import { t } from './i18n';
import { usePayees } from './api/payeesApi';
import type { Again } from './features/confirm/again';
import type { ConfiguredType } from './api/proxyApi';
import { ActivityHub } from './features/activity/ActivityHub';
import { heldKey, useHeldPayments, useHeldPush } from './api/heldApi';
import { Icon } from './components/Icon';
import { HarbourScene } from './components/Harbour';
import { now, timeOfDay } from './clock';

type Overlay = null | 'transfer' | 'account' | 'paynow' | 'qr' | 'receive' | 'moneylock' | 'limits' | 'alerts' | 'bills' | 'upcoming' | 'giro' | 'overseas';

export function App() {
  const { session, leaving, expired, onSignedIn } = useSession();
  return (
    <div className={`stage t-${timeOfDay(now())}`}>
      <div className="backdrop" aria-hidden="true">
        <HarbourScene viewBox="0 0 390 420" />
      </div>
      <div className="screen">
        {session ? (
          <QueryClientProvider key={session.id} client={session.client}>
            <Signed />
          </QueryClientProvider>
        ) : leaving ? (
          <Leaving {...leaving} />
        ) : (
          <SignIn expired={expired} onSignedIn={onSignedIn} />
        )}
      </div>
    </div>
  );
}

/** Between the customer's account and the sign-in page, until the bank has ended the session. */
function Leaving({ failed, tryAgain }: { failed: boolean; tryAgain: () => Promise<void> }) {
  // Only the customer's own try shows: the ones the app makes change nothing here, so a screen reader is not told each time.
  const [trying, setTrying] = useState(false);
  const again = () => {
    setTrying(true);
    void tryAgain().finally(() => setTrying(false));
  };
  if (failed) return <NoticeView tone="wait" title={t('logout.failed.title')} body={t('logout.failed.body')} primary={{ label: t(trying ? 'logout.again' : 'common.retry'), onClick: again, disabled: trying }} />;
  return (
    <div className="view">
      <div className="proc">
        <p role="status">{t('logout.working')}</p>
      </div>
    </div>
  );
}

const PAYS: ReadonlySet<Overlay> = new Set<Overlay>(['transfer', 'account', 'paynow', 'qr', 'bills', 'overseas']);
/** How long Home follows the payments live after a payment form was closed: what was just started may still change. */
const FOLLOW_MS = 10 * 60_000;

function Signed() {
  const home = useHome();
  const [tab, setTab] = useState<Tab>('home');
  const [overlay, setOverlay] = useState<Overlay>(null);
  const [payTarget, setPayTarget] = useState<Payee | null>(null);
  // A type the bank added by configuration: PayNow opens under the bank's name and pays with that type (#682).
  const [payType, setPayType] = useState<ConfiguredType | null>(null);
  const [subview, setSubview] = useState(false);
  // Home or Activity on screen, not a form or a page opened from them.
  const seen = overlay === null && !subview && (tab === 'home' || tab === 'activity');
  const held = useHeldPayments({ seen });
  const qc = useQueryClient();
  // Back on Home from another tab or page: a payment the bank let go meanwhile shows now, unless the list was read a few seconds ago.
  const onHome = overlay === null && !subview && tab === 'home';
  useEffect(() => {
    if (onHome) void qc.refetchQueries({ queryKey: heldKey, type: 'active', stale: true });
  }, [onHome, qc]);
  const waitingStale = held.isError || (!held.data && held.errorUpdateCount > 0);
  // Read only when a payment to confirm names a saved payee, to fill it in when the customer starts again.
  const payees = usePayees((held.data?.toConfirm ?? []).some((p) => p.payeeId !== ''));
  // The payment the banner on Home opens, and what is known of one that ran out of time when the customer starts again.
  const [opened, setOpened] = useState<string | null>(null);
  const [again, setAgain] = useState<Again | null>(null);
  const [follow, setFollow] = useState(false);
  useEffect(() => {
    if (!follow) return;
    const id = setTimeout(() => setFollow(false), FOLLOW_MS);
    return () => clearTimeout(id);
  }, [follow]);
  // A stream is one open connection for each customer, so it is open only while something here can change: a payment waits, or one was
  // just made. A payment's own screens follow it themselves, on the same stream. Anything else is read when the app or a tab is opened again.
  const canChange = follow || (held.data?.held.length ?? 0) > 0 || (held.data?.toConfirm ?? []).some((p) => !p.timedOut);
  useHeldPush(overlay === null && !subview && canChange);
  const methods = usePayMethods();
  // Direct debits follow the bank's methods list (#681): no row and no call when the bank does not offer them.
  // Read again on every visit to Pay, so a list that could not be read does not stay missing until the next sign-in. A read on its way is kept.
  const readMethods = methods.refetch;
  // Known from the first try that fails until an answer comes, also while the list is read again: the rows and the message stay where they are.
  // With an earlier list on the page, that list stays and the message says it may be out of date.
  const unread = methods.isError || methods.failureCount > 0 || (!methods.data && methods.errorUpdateCount > 0);
  useEffect(() => {
    if (tab === 'pay') void readMethods({ cancelRefetch: false });
  }, [tab, readMethods]);
  const giro = methods.data?.directDebitsOffered === true;
  const directDebits = useDirectDebits(giro);

  const accounts = home.data?.accounts ?? [];
  const close = () => {
    // A payment may have just been held: read the held list again when the customer is back.
    void qc.invalidateQueries({ queryKey: heldKey });
    if (PAYS.has(overlay)) setFollow(true);
    setOverlay(null);
    setPayTarget(null);
    setPayType(null);
    setAgain(null);
    setOpened(null);
    setTab('home');
  };

  const openPayment = (paymentId: string) => {
    setOpened(paymentId);
    setTab('activity');
  };
  const selectTab = (next: Tab) => {
    setOpened(null);
    setTab(next);
  };
  const startAgain = async (a: Again) => {
    // The form takes the payee when it opens, so a list still on its way is awaited. If it cannot be read, the customer enters the payee.
    const saved = a.payeeId ? (payees.data ?? (await payees.refetch()).data) : undefined;
    setAgain(a);
    setPayTarget(saved?.find((p) => p.payeeId === a.payeeId) ?? null);
    setPayType(addedTypeOf(methods.data?.methods.find((m) => m.type === a.channelType)));
    setOverlay(a.form);
  };

  if (overlay === 'transfer' && accounts.length >= 2) {
    return <TransferFlow again={again} accounts={accounts} onExit={close} onOpenMoneyLock={() => setOverlay('moneylock')} onOpenLimits={() => setOverlay('limits')} />;
  }
  if (overlay === 'account' && accounts.length >= 1) {
    return <PayAccount again={again} accounts={accounts} payee={payTarget} onExit={close} onUpcoming={() => { setAgain(null); setPayTarget(null); setOverlay('upcoming'); }} onOpenMoneyLock={() => setOverlay('moneylock')} onOpenLimits={() => setOverlay('limits')} />;
  }
  if ((overlay === 'paynow' || overlay === 'qr') && accounts.length >= 1) {
    return <PayProxy again={again} mode={overlay === 'qr' ? 'qr' : 'proxy'} paymentType={overlay === 'paynow' ? payType : null} accounts={accounts} payee={payTarget} onExit={close} onOpenMoneyLock={() => setOverlay('moneylock')} onOpenLimits={() => setOverlay('limits')} />;
  }
  if (overlay === 'moneylock' && accounts.length >= 1) {
    return <MoneyLock accounts={accounts} onExit={close} />;
  }
  if (overlay === 'alerts') {
    return <ActivityHub root="alerts" accounts={accounts} onAgain={(a) => void startAgain(a)} onExit={close} onOpenScreen={setOverlay} />;
  }
  if (overlay === 'bills' && accounts.length >= 1) {
    return <PayBill again={again} accounts={accounts} onExit={close} onUpcoming={() => { setAgain(null); setOverlay('upcoming'); }} onOpenMoneyLock={() => setOverlay('moneylock')} onOpenLimits={() => setOverlay('limits')} />;
  }
  if (overlay === 'upcoming') {
    return <Upcoming accounts={accounts} onPayAccount={() => setOverlay('account')} onPayBill={() => setOverlay('bills')} onExit={close} />;
  }
  if (overlay === 'giro' && giro) {
    return <DirectDebits accounts={accounts} onExit={close} />;
  }
  if (overlay === 'overseas' && accounts.length >= 1) {
    return <Overseas again={again} accounts={accounts} onExit={close} onActivity={() => { close(); setTab('activity'); }} />;
  }
  if (overlay === 'limits') {
    return <Limits onExit={close} />;
  }
  if (overlay === 'receive' && accounts.length >= 1) {
    return <Receive accounts={accounts} onExit={close} />;
  }

  const onAction = (a: QuickAction) => {
    if (a === 'transfer') setOverlay('transfer');
    else if (a === 'payees') setTab('payees');
    else if (a === 'paynow') setOverlay('paynow');
    else if (a === 'bills') setOverlay('bills');
  };
  const onHub = (a: HubAction) => {
    setPayTarget(null);
    setPayType(null);
    if (typeof a === 'object') {
      setPayType(a);
      setOverlay('paynow');
    } else if (a === 'payees') setTab('payees');
    else setOverlay(a);
  };

  return (
    <div className="view">
      {tab === 'home' ? <HomeScreen home={home.data} error={home.error} onAction={onAction} onProfile={() => setTab('profile')} onAlerts={() => setOverlay('alerts')} held={held.data?.held ?? []} toConfirm={held.data?.toConfirm ?? []} waitingStale={waitingStale} onOpenPayment={openPayment} onOpenHeld={() => setTab('activity')} /> : null}
      {tab === 'pay' ? (
        <Pay accounts={accounts} onAction={onHub} methods={methods.data?.methods ?? null} loading={methods.isPending && !unread} unread={unread ? { reading: methods.isFetching, again: () => void readMethods() } : undefined} directDebits={giro} giroWaiting={(directDebits.data ?? []).filter((d) => d.status === 'PENDING_APPROVAL').length} />
      ) : null}
      {tab === 'activity' ? <ActivityHub root="activity" accounts={accounts} held={held.data?.held ?? []} heldLoading={held.isPending} toConfirm={held.data?.toConfirm ?? []} waitingStale={waitingStale} startAt={opened} onAgain={(a) => void startAgain(a)} onSubview={setSubview} /> : null}
      {tab === 'payees' ? (
        <Payees
          onSubview={setSubview}
          onPay={(p) => {
            setPayTarget(p);
            setOverlay(p.proxyType ? 'paynow' : 'account');
          }}
        />
      ) : null}
      {tab === 'profile' ? (
        <>
          <AppBar root title={t('profile.title')} />
          <div className="content">
            <button type="button" className="vst" onClick={() => setOverlay('receive')} style={{ marginTop: 16 }}>
              <span className="tile sand">
                <Icon name="wallet" />
              </span>
              <span className="tx">
                <b>{t('pay.receive')}</b>
                <span>{t('pay.receive.sub')}</span>
              </span>
              <Icon name="chev" />
            </button>
            <button type="button" className="vst" onClick={() => setOverlay('moneylock')} style={{ marginTop: 12 }}>
              <span className="tile">
                <Icon name="lock" />
              </span>
              <span className="tx">
                <b>{t('ml.title')}</b>
                <span>{t('ml.profile.sub')}</span>
              </span>
              <Icon name="chev" />
            </button>
            <button type="button" className="vst" onClick={() => setOverlay('limits')} style={{ marginTop: 12 }}>
              <span className="tile">
                <Icon name="gauge" />
              </span>
              <span className="tx">
                <b>{t('limits.title')}</b>
                <span>{t('profile.limits.sub')}</span>
              </span>
              <Icon name="chev" />
            </button>
            <button type="button" className="btn primary" onClick={signOut} style={{ marginTop: 16 }}>
              {t('profile.signout')}
            </button>
          </div>
        </>
      ) : null}
      {(tab === 'payees' || tab === 'activity') && subview ? null : <TabBar current={tab} onSelect={selectTab} />}
    </div>
  );
}

/** The Pay page, which says when a payment abroad is still being checked. It looks each time the page opens. */
function Pay({ accounts, ...hub }: Omit<Parameters<typeof PayHub>[0], 'checking'> & { accounts: ReadonlyArray<Account> }) {
  return <PayHub {...hub} checking={Boolean(useOpenOrder('overseas', accounts))} />;
}
