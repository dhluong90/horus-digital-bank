import { useEffect, useState } from 'react';
import { ApiError, SESSION_EXPIRED, sessionEvents } from './api/client';
import { useQueryClient } from '@tanstack/react-query';
import { keys, useHome, useSignOut } from './api/queries';
import { AppBar, TabBar, type Tab } from './components/Chrome';
import { SignIn } from './features/auth/SignIn';
import { HomeScreen, type QuickAction } from './features/home/Home';
import { usePayMethods } from './api/methodsApi';
import { PayHub, type HubAction } from './features/pay/PayHub';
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
import { Overseas } from './features/overseas/Overseas';
import { TransferFlow } from './features/transfer/TransferFlow';
import { t } from './i18n';
import type { ConfiguredType } from './api/proxyApi';
import { ActivityHub } from './features/activity/ActivityHub';
import { heldKey, useHeldPayments } from './api/heldApi';
import { Icon } from './components/Icon';
import { HarbourScene } from './components/Harbour';
import { now, timeOfDay } from './clock';

type Overlay = null | 'transfer' | 'account' | 'paynow' | 'qr' | 'receive' | 'moneylock' | 'limits' | 'alerts' | 'bills' | 'upcoming' | 'giro' | 'overseas';

export function App() {
  const home = useHome();
  const qc = useQueryClient();
  const [expired, setExpired] = useState(false);
  useEffect(() => {
    // Only a session that was open can end: a first visit's 401 is not an expiry.
    const on = () => {
      if (qc.getQueryData(keys.home) !== undefined) setExpired(true);
    };
    sessionEvents.addEventListener(SESSION_EXPIRED, on);
    return () => sessionEvents.removeEventListener(SESSION_EXPIRED, on);
  }, [qc]);
  const signedOut = expired || (home.error instanceof ApiError && home.error.problem.status === 401);
  return (
    <div className={`stage t-${timeOfDay(now())}`}>
      <div className="backdrop" aria-hidden="true">
        <HarbourScene viewBox="0 0 390 420" />
      </div>
      <div className="screen">{signedOut ? <SignIn expired={expired} onSignedIn={() => setExpired(false)} /> : <Signed />}</div>
    </div>
  );
}

function Signed() {
  const home = useHome();
  const [tab, setTab] = useState<Tab>('home');
  const [overlay, setOverlay] = useState<Overlay>(null);
  const [payTarget, setPayTarget] = useState<Payee | null>(null);
  // A type the bank added by configuration: PayNow opens under the bank's name and pays with that type (#682).
  const [payType, setPayType] = useState<ConfiguredType | null>(null);
  const [subview, setSubview] = useState(false);
  const signOut = useSignOut();
  const held = useHeldPayments();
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
  const qc = useQueryClient();
  const close = () => {
    // A payment may have just been held: read the held list again when the customer is back.
    void qc.invalidateQueries({ queryKey: heldKey });
    setOverlay(null);
    setPayTarget(null);
    setPayType(null);
    setTab('home');
  };

  if (overlay === 'transfer' && accounts.length >= 2) {
    return <TransferFlow accounts={accounts} onExit={close} onOpenMoneyLock={() => setOverlay('moneylock')} onOpenLimits={() => setOverlay('limits')} />;
  }
  if (overlay === 'account' && accounts.length >= 1) {
    return <PayAccount accounts={accounts} payee={payTarget} onExit={close} onOpenMoneyLock={() => setOverlay('moneylock')} onOpenLimits={() => setOverlay('limits')} />;
  }
  if ((overlay === 'paynow' || overlay === 'qr') && accounts.length >= 1) {
    return <PayProxy mode={overlay === 'qr' ? 'qr' : 'proxy'} paymentType={overlay === 'paynow' ? payType : null} accounts={accounts} payee={payTarget} onExit={close} onOpenMoneyLock={() => setOverlay('moneylock')} onOpenLimits={() => setOverlay('limits')} />;
  }
  if (overlay === 'moneylock' && accounts.length >= 1) {
    return <MoneyLock accounts={accounts} onExit={close} />;
  }
  if (overlay === 'alerts') {
    return <ActivityHub root="alerts" accounts={accounts} onExit={close} />;
  }
  if (overlay === 'bills' && accounts.length >= 1) {
    return <PayBill accounts={accounts} onExit={close} onUpcoming={() => setOverlay('upcoming')} onOpenMoneyLock={() => setOverlay('moneylock')} onOpenLimits={() => setOverlay('limits')} />;
  }
  if (overlay === 'upcoming') {
    return <Upcoming accounts={accounts} onPay={() => setOverlay('bills')} onExit={close} />;
  }
  if (overlay === 'giro' && giro) {
    return <DirectDebits accounts={accounts} onExit={close} />;
  }
  if (overlay === 'overseas' && accounts.length >= 1) {
    return <Overseas accounts={accounts} onExit={close} />;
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
      {tab === 'home' ? <HomeScreen home={home.data} error={home.error} onAction={onAction} onProfile={() => setTab('profile')} onAlerts={() => setOverlay('alerts')} held={held.data ?? []} onOpenHeld={() => setTab('activity')} /> : null}
      {tab === 'pay' ? (
        <PayHub onAction={onHub} methods={methods.data?.methods ?? null} loading={methods.isPending && !unread} unread={unread ? { reading: methods.isFetching, again: () => void readMethods() } : undefined} directDebits={giro} giroWaiting={(directDebits.data ?? []).filter((d) => d.status === 'PENDING_APPROVAL').length} />
      ) : null}
      {tab === 'activity' ? <ActivityHub root="activity" accounts={accounts} held={held.data ?? []} heldLoading={held.isPending} onSubview={setSubview} /> : null}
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
            <button type="button" className="btn primary" disabled={signOut.isPending} onClick={() => signOut.mutate()} style={{ marginTop: 16 }}>
              {signOut.isPending ? t('profile.signingOut') : t('profile.signout')}
            </button>
          </div>
        </>
      ) : null}
      {(tab === 'payees' || tab === 'activity') && subview ? null : <TabBar current={tab} onSelect={setTab} />}
    </div>
  );
}
