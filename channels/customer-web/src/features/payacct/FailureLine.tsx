import { ErrorBanner } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { lineOf, type Notice } from './problems';

/** A failed try on one line under the details: calm for a wait or an unknown result, red when the customer must change something. */
export function FailureLine({ notice }: { notice: Notice | null }) {
  return notice ? <ErrorBanner tone={notice.tone}>{lineOf(notice)}</ErrorBanner> : null;
}

/** The same, small, in the place of a hint under an amount. */
export function FailureHint({ notice }: { notice: Notice }) {
  return (
    <p className={notice.tone === 'error' ? 'hint error' : 'hint calm'} role="alert">
      <Icon name="info" /> {lineOf(notice)}
    </p>
  );
}
