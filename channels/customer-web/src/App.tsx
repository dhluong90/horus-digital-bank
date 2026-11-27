import { useEffect, useState } from 'react';
import { ApiError, SESSION_EXPIRED, sessionEvents } from './api/client';
import { useQueryClient } from '@tanstack/react-query';
import { keys, useHome, useSignOut } from './api/queries';
import { AppBar, TabBar, type Tab } from './components/Chrome';
import { SignIn } from './features/auth/SignIn';
import { HomeScreen, type QuickAction } from './features/home/Home';
import { PayHub } from './features/pay/PayHub';
import { ComingSoon } from './features/placeholders/ComingSoon';
import { TransferFlow } from './features/transfer/TransferFlow';
import { t } from './i18n';
import { HarbourScene } from './components/Harbour';
import { now, timeOfDay } from './clock';

type Overlay = null | 'transfer' | 'paynow' | 'bills';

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
  const signOut = useSignOut();

  const accounts = home.data?.accounts ?? [];
  const close = () => {
    setOverlay(null);
    setTab('home');
  };

  if (overlay === 'transfer' && accounts.length >= 2) {
    return <TransferFlow accounts={accounts} onExit={close} />;
  }
  if (overlay === 'paynow' || overlay === 'bills') {
    return (
      <div className="view">
        <AppBar title={t(overlay === 'paynow' ? 'pay.paynow' : 'pay.bills')} onBack={() => setOverlay(null)} />
        <ComingSoon icon={overlay === 'paynow' ? 'plane' : 'bill'} line={overlay === 'paynow' ? 'soon.paynow' : 'soon.bills'} />
      </div>
    );
  }

  const onAction = (a: QuickAction) => {
    if (a === 'transfer') setOverlay('transfer');
    else if (a === 'payees') setTab('payees');
    else setOverlay(a);
  };

  return (
    <div className="view">
      {tab === 'home' ? <HomeScreen home={home.data} error={home.error} onAction={onAction} onProfile={() => setTab('profile')} /> : null}
      {tab === 'pay' ? (
        <>
          <AppBar root title={t('pay.title')} />
          <PayHub onTransfer={() => setOverlay('transfer')} />
        </>
      ) : null}
      {tab === 'activity' ? (
        <>
          <AppBar root title={t('tab.activity')} />
          <ComingSoon icon="list" line="soon.activity" />
        </>
      ) : null}
      {tab === 'payees' ? (
        <>
          <AppBar root title={t('tab.payees')} />
          <ComingSoon icon="people" line="soon.payees" />
        </>
      ) : null}
      {tab === 'profile' ? (
        <>
          <AppBar root title={t('profile.title')} />
          <div className="content">
            <button type="button" className="btn primary" disabled={signOut.isPending} onClick={() => signOut.mutate()} style={{ marginTop: 16 }}>
              {signOut.isPending ? t('profile.signingOut') : t('profile.signout')}
            </button>
          </div>
        </>
      ) : null}
      <TabBar current={tab} onSelect={setTab} />
    </div>
  );
}
