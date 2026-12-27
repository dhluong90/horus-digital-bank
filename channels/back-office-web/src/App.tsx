import { useAuth } from './auth/AuthContext';
import type { AreaId } from './config';
import { Shell } from './components/Shell';
import { Skeleton } from './components/parts';
import { segments, useLocation } from './router';
import { ApprovalsScreen } from './features/approvals/ApprovalsScreen';
import { BlocksScreen } from './features/blocks/BlocksScreen';
import { HomeScreen } from './features/home/HomeScreen';
import { LimitsScreen } from './features/limits/LimitsScreen';
import { MatchScreen } from './features/match/MatchScreen';
import { RepairScreen } from './features/repair/RepairScreen';
import { SignInScreen } from './features/signin/SignInScreen';
import { EvidenceScreen } from './features/trace/EvidenceScreen';
import { SearchScreen } from './features/trace/SearchScreen';
import { TraceScreen } from './features/trace/TraceScreen';

function Routes() {
  const { path } = useLocation();
  const [area = '', a, b] = segments(path);
  switch (area) {
    case '':
      return <Page id="home"><HomeScreen /></Page>;
    case 'repair':
      return <Page id="repair"><RepairScreen caseId={a} /></Page>;
    case 'approvals':
      return <Page id="approvals"><ApprovalsScreen kind={a} id={b} /></Page>;
    case 'limits':
      return <Page id="limits"><LimitsScreen /></Page>;
    case 'blocks':
      return <Page id="blocks"><BlocksScreen /></Page>;
    case 'search':
      return <Page id="search"><SearchScreen /></Page>;
    case 'trace':
      return <Page id="search">{a ? <TraceScreen paymentId={a} /> : <SearchScreen />}</Page>;
    case 'evidence':
      return <Page id="search">{a ? <EvidenceScreen paymentId={a} /> : <SearchScreen />}</Page>;
    case 'match':
      return <Page id="match"><MatchScreen runId={a} /></Page>;
    default:
      return <Page id="home"><HomeScreen /></Page>;
  }
}

/** The shell around a screen. The navigation hides an area the token does not open; the API refuses it anyway. */
function Page({ id, children }: { id: AreaId; children: React.ReactNode }) {
  return <Shell active={id}>{children}</Shell>;
}

export function App() {
  const { state } = useAuth();
  if (state.status === 'loading') {
    return (
      <div style={{ padding: 48 }}>
        <Skeleton rows={3} />
      </div>
    );
  }
  if (state.status === 'signedOut') return <SignInScreen message={state.message} />;
  return <Routes />;
}
