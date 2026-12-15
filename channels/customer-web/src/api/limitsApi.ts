import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { ApiError, paymentsApi, toApiError } from './client';
import type { CustomerLimit, Money } from './types';

export const limitKeys = { list: ['customer-limits'] as const };

/** The customer's own daily limits, one per payment type. Never cached: every figure is the bank's, shown as given. */
export function useCustomerLimits() {
  return useQuery<CustomerLimit[], ApiError>({
    queryKey: limitKeys.list,
    gcTime: 0,
    staleTime: 0,
    queryFn: async () => {
      const { data, error, response } = await paymentsApi.GET('/v1/payments/limits');
      if (!data) throw toApiError(error, response.status);
      return data.limits;
    },
  });
}

interface SetLimitVars {
  limitType: string;
  limit: Money;
  idempotencyKey: string;
  /** Only for a raise, after "Confirm it's you". The server decides whether one is needed. */
  stepUpToken?: string;
}

/** The step-up token is a variable here, so the cache must not keep it. */
export function useSetLimit() {
  const qc = useQueryClient();
  return useMutation<CustomerLimit, ApiError, SetLimitVars>({
    gcTime: 0,
    mutationFn: async ({ limitType, limit, idempotencyKey, stepUpToken }) => {
      const { data, error, response } = await paymentsApi.POST('/v1/payments/limits/{limitType}:set', {
        params: { path: { limitType }, header: { 'Idempotency-Key': idempotencyKey } },
        body: { limit, ...(stepUpToken ? { stepUpToken } : {}) },
      });
      if (!data) throw toApiError(error, response.status);
      return data;
    },
    onSuccess: () => qc.invalidateQueries({ queryKey: limitKeys.list }),
  });
}

/** Keeping the lower limit needs no step-up. */
export function useCancelLimitRaise() {
  const qc = useQueryClient();
  return useMutation<CustomerLimit, ApiError, { limitType: string; idempotencyKey: string }>({
    mutationFn: async ({ limitType, idempotencyKey }) => {
      const { data, error, response } = await paymentsApi.POST('/v1/payments/limits/{limitType}:cancel-raise', {
        params: { path: { limitType }, header: { 'Idempotency-Key': idempotencyKey } },
      });
      if (!data) throw toApiError(error, response.status);
      return data;
    },
    onSuccess: () => qc.invalidateQueries({ queryKey: limitKeys.list }),
  });
}
