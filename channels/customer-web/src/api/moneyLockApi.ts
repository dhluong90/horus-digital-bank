import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { ApiError, paymentsApi, toApiError } from './client';
import type { Money, MoneyLock } from './types';

export const moneyLockKeys = { list: ['money-locks'] as const };

/**
 * The customer's active locks. Never cached: the figures are the bank's, shown as given.
 * TODO(#308): the BFF gap routes will add Available when there are no locks, a read of a released lock,
 * the unlock wait hours before a request, and pagination. Until then the list is the first page and
 * an empty list carries no Available.
 */
export function useMoneyLocks() {
  return useQuery<MoneyLock[], ApiError>({
    queryKey: moneyLockKeys.list,
    gcTime: 0,
    staleTime: 0,
    queryFn: async () => {
      const { data, error, response } = await paymentsApi.GET('/v1/payments/money-locks');
      if (!data) throw toApiError(error, response.status);
      return data.locks;
    },
  });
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
    onSuccess: () => qc.invalidateQueries({ queryKey: moneyLockKeys.list }),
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
    onSuccess: () => qc.invalidateQueries({ queryKey: moneyLockKeys.list }),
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
    onSuccess: () => qc.invalidateQueries({ queryKey: moneyLockKeys.list }),
  });
}

/** The BFF's own sentence for a refusal, as given. Offline or an unreadable answer has no BFF wording, so null. */
export function bffWording(e: unknown): string | null {
  return e instanceof ApiError && typeof e.problem.detail === 'string' && e.problem.detail.trim() !== '' ? e.problem.detail : null;
}
