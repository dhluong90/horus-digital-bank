import { MutationCache, QueryClient } from '@tanstack/react-query';
import { askAgain, retryRead } from './askAgain';

/**
 * Server state lives only in memory: nothing from the API is persisted by the app or its service worker.
 * The one exception is the note of an order without an answer (features/checking/openOrder.ts), which names neither
 * payee nor amount. It holds a SHA-256 of the request key and the account paid from, which only hides the number, and stays after sign-out.
 * A command tried while offline fails at once and says so: paused, it would go out later without the customer.
 */
export function createQueryClient(): QueryClient {
  // A settled command is dropped at once. Its body may carry a step-up token or a password, and nothing here reads it again.
  const mutationCache: MutationCache = new MutationCache({ onSettled: (_data, _error, _variables, _onMutateResult, mutation) => mutationCache.remove(mutation) });
  return new QueryClient({ mutationCache, defaultOptions: { queries: { staleTime: 0, refetchOnWindowFocus: true, retry: retryRead, refetchInterval: askAgain() }, mutations: { networkMode: 'always' } } });
}
