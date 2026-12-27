import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { ApiError, paymentsApi, toApiError } from './client';
import type { DirectDebit, Money } from './types';

export const giroKeys = { list: ['direct-debits'] as const };

/** Read from the bank each time: the list is never a stale copy. */
export function useDirectDebits(enabled = true) {
  return useQuery<DirectDebit[], ApiError>({
    queryKey: giroKeys.list,
    enabled,
    queryFn: async () => {
      const { data, error, response } = await paymentsApi.GET('/v1/payments/direct-debits');
      if (!data) throw toApiError(error, response.status);
      return data.directDebits;
    },
  });
}

export type GiroAction =
  | { kind: 'approve'; mandateId: string; limit: Money; stepUpToken: string }
  | { kind: 'reject'; mandateId: string }
  | { kind: 'set-limit'; mandateId: string; limit: Money; stepUpToken?: string }
  | { kind: 'cancel'; mandateId: string; stepUpToken: string };

/** One mutation for the four writes. The one-time step-up token is a variable, so nothing is cached (gcTime 0). */
export function useGiroAction() {
  const qc = useQueryClient();
  return useMutation<DirectDebit, ApiError, { action: GiroAction; idempotencyKey: string }>({
    gcTime: 0,
    mutationFn: async ({ action, idempotencyKey }) => {
      const params = { path: { mandateId: action.mandateId }, header: { 'Idempotency-Key': idempotencyKey } };
      const result = await (async () => {
        switch (action.kind) {
          case 'approve':
            return paymentsApi.POST('/v1/payments/direct-debits/{mandateId}:approve', { params, body: { perDebitLimit: action.limit, stepUpToken: action.stepUpToken } });
          case 'reject':
            return paymentsApi.POST('/v1/payments/direct-debits/{mandateId}:reject', { params });
          case 'set-limit':
            return paymentsApi.POST('/v1/payments/direct-debits/{mandateId}:set-limit', {
              params,
              body: { perDebitLimit: action.limit, ...(action.stepUpToken ? { stepUpToken: action.stepUpToken } : {}) },
            });
          case 'cancel':
            return paymentsApi.POST('/v1/payments/direct-debits/{mandateId}:cancel', { params, body: { stepUpToken: action.stepUpToken } });
        }
      })();
      if (!result.data) throw toApiError(result.error, result.response.status);
      return result.data;
    },
    onSuccess: () => qc.invalidateQueries({ queryKey: giroKeys.list }),
  });
}
