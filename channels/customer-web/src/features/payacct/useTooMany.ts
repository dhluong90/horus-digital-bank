import { useCooldown } from '../../components/useCooldown';
import { retryAfterOf, tooManyLine } from './problems';

/** For a command button: words a "too many tries" refusal, and says when the button may be used again. */
export function useTooMany() {
  const cooldown = useCooldown();
  return {
    /** Keep the button off while true. */
    waiting: cooldown.active,
    /** The line to show, with the wait started; null when the failure is something else. */
    lineFor: (e: unknown): string | null => {
      const wait = retryAfterOf(e);
      const line = tooManyLine(e);
      if (line && wait) cooldown.start(wait);
      return line;
    },
  };
}
