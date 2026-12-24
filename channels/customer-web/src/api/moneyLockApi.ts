import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { ApiError, isTooMany, isUnknown, paymentsApi, toApiError } from './client';
import type { Money, MoneyLock, MoneyLockAvailability, MoneyLockPolicy, MoneyLockRead } from './types';

export const moneyLockKeys = {
  all: ['money-locks'] as const,
  list: ['money-locks', 'list'] as const,
  availability: (accountId: string) => ['money-locks', 'availability', accountId] as const,
  one: (lockId: string) => ['money-locks', 'one', lockId] as const,
  policy: ['money-lock-policy'] as const,
};

/** The BFF caps a page at 20; a customer has few locks, so the pages are read to the end (bounded) and the list is whole. */
const MAX_PAGES = 10;

/** The customer's active locks, oldest first, all pages. Never cached: the figures are the bank's, shown as given. */
export function useMoneyLocks() {
  return useQuery<MoneyLock[], ApiError>({
    queryKey: moneyLockKeys.list,
    gcTime: 0,
    staleTime: 0,
    queryFn: async () => {
      const locks: MoneyLock[] = [];
      let cursor: string | undefined;
      for (let page = 0; page < MAX_PAGES; page += 1) {
        const { data, error, response } = await paymentsApi.GET('/v1/payments/money-locks', { params: { query: { limit: 20, ...(cursor ? { cursor } : {}) } } });
        if (!data) throw toApiError(error, response.status);
        locks.push(...data.locks);
        cursor = data.nextCursor;
        if (!cursor) break;
      }
      return locks;
    },
  });
}

/** Balance and Available of one account as payments computes them, with or without a lock. Never cached. */
export function useMoneyLockAvailability(accountId: string | undefined) {
  return useQuery<MoneyLockAvailability, ApiError>({
    queryKey: moneyLockKeys.availability(accountId ?? ''),
    enabled: !!accountId,
    gcTime: 0,
    staleTime: 0,
    queryFn: async () => {
      const { data, error, response } = await paymentsApi.GET('/v1/payments/money-locks/availability', { params: { query: { accountId: accountId ?? '' } } });
      if (!data) throw toApiError(error, response.status);
      return data;
    },
  });
}

/** One lock by id, a released one too (screen 35). Never cached. */
export function useMoneyLockById(lockId: string | undefined) {
  return useQuery<MoneyLockRead, ApiError>({
    queryKey: moneyLockKeys.one(lockId ?? ''),
    enabled: !!lockId,
    gcTime: 0,
    staleTime: 0,
    queryFn: async () => {
      const { data, error, response } = await paymentsApi.GET('/v1/payments/money-locks/{lockId}', { params: { path: { lockId: lockId ?? '' } } });
      if (!data) throw toApiError(error, response.status);
      return data;
    },
  });
}

/** The unlock wait in whole hours, from the bank profile; undefined until the BFF has answered. */
export function useUnlockWaitHours(): number | undefined {
  const q = useQuery<MoneyLockPolicy, ApiError>({
    queryKey: moneyLockKeys.policy,
    staleTime: 5 * 60_000,
    queryFn: async () => {
      const { data, error, response } = await paymentsApi.GET('/v1/payments/money-locks/policy');
      if (!data) throw toApiError(error, response.status);
      return data;
    },
  });
  return q.data?.unlockWaitHours;
}

interface WriteOptions {
  idempotencyKey: string;
}

export function useLockFunds() {
  const qc = useQueryClient();
  return useMutation<MoneyLock, ApiError, WriteOptions & { accountId: string; amount: Money }>({
    mutationFn: async ({ accountId, amount, idempotencyKey }) => {
      const { data, error, response } = await paymentsApi.POST('/v1/payments/money-locks', {
        body: { accountId, amount },
        params: { header: { 'Idempotency-Key': idempotencyKey } },
      });
      if (!data) throw toApiError(error, response.status);
      return data;
    },
    onSuccess: () => qc.invalidateQueries({ queryKey: moneyLockKeys.all }),
  });
}

/** The step-up token is a variable here, so the cache must not keep it. */
export function useRequestUnlock() {
  const qc = useQueryClient();
  return useMutation<MoneyLock, ApiError, WriteOptions & { lockId: string; stepUpToken: string }>({
    gcTime: 0,
    mutationFn: async ({ lockId, stepUpToken, idempotencyKey }) => {
      const { data, error, response } = await paymentsApi.POST('/v1/payments/money-locks/{lockId}:request-unlock', {
        params: { path: { lockId }, header: { 'Idempotency-Key': idempotencyKey } },
        body: { stepUpToken },
      });
      if (!data) throw toApiError(error, response.status);
      return data;
    },
    onSuccess: () => qc.invalidateQueries({ queryKey: moneyLockKeys.all }),
  });
}

/** Keeping the money locked needs no step-up. */
export function useCancelUnlock() {
  const qc = useQueryClient();
  return useMutation<MoneyLock, ApiError, WriteOptions & { lockId: string }>({
    mutationFn: async ({ lockId, idempotencyKey }) => {
      const { data, error, response } = await paymentsApi.POST('/v1/payments/money-locks/{lockId}:cancel-unlock', {
        params: { path: { lockId }, header: { 'Idempotency-Key': idempotencyKey } },
      });
      if (!data) throw toApiError(error, response.status);
      return data;
    },
    onSuccess: () => qc.invalidateQueries({ queryKey: moneyLockKeys.all }),
  });
}

/** The BFF's own sentence for a refusal, as given: its `detail`, else its `title`. Offline or an unreadable answer has none, so null. */
export function bffWording(e: unknown): string | null {
  // Worded by the app: the edge's own text for a rate limit is not for customers, and a 503 cannot know that nothing was done.
  if (!(e instanceof ApiError) || isTooMany(e) || isUnknown(e)) return null;
  const { detail, title } = e.problem;
  for (const text of [detail, title]) if (typeof text === 'string' && text.trim() !== '') return text;
  return null;
}
