import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { ApiError, paymentsApi, toApiError } from './client';
import { fetchPayment } from './queries';
import type { Money, PaymentStatus, StandingInstruction } from './types';

export const schedKeys = {
  plans: ['standing-instructions'] as const,
  once: ['scheduled-once'] as const,
  skip: (instructionId: string, date: string) => ['skip-try', instructionId, date] as const,
};

/** The customer's repeating payments, newest first. The server holds the run dates; the app only shows them. */
export function useStandingInstructions() {
  return useQuery<StandingInstruction[], ApiError>({
    queryKey: schedKeys.plans,
    queryFn: async () => {
      const { data, error, response } = await paymentsApi.GET('/v1/payments/standing-instructions');
      if (!data) throw toApiError(error, response.status);
      return data.data;
    },
  });
}

type PlanAction = 'skip' | 'stop';

/** Skip the next payment of a plan, or stop the plan. Neither asks for step-up (D-122). One key per intent. */
export function usePlanAction(action: PlanAction) {
  const qc = useQueryClient();
  return useMutation<StandingInstruction, ApiError, { instructionId: string; idempotencyKey: string }>({
    mutationFn: async ({ instructionId, idempotencyKey }) => {
      const params = { path: { instructionId }, header: { 'Idempotency-Key': idempotencyKey } };
      const { data, error, response } =
        action === 'skip'
          ? await paymentsApi.POST('/v1/payments/standing-instructions/{instructionId}:skip', { params })
          : await paymentsApi.POST('/v1/payments/standing-instructions/{instructionId}:stop', { params });
      if (!data) throw toApiError(error, response.status);
      return data;
    },
    onSuccess: () => qc.invalidateQueries({ queryKey: schedKeys.plans }),
  });
}

/** One try at skipping a plan's payment of one date. */
export interface SkipTry {
  key: string;
  /** The last word on it is missing: it may have been done. */
  lost: boolean;
}

/**
 * The skip command does not name the date it means, so the app ties each key to one: the same date always goes out under the
 * same key, however often its sheet is opened. Kept in memory for this visit; signing out clears it.
 */
export function useSkipTries() {
  const qc = useQueryClient();
  return {
    of(instructionId: string, date: string): SkipTry {
      const queryKey = schedKeys.skip(instructionId, date);
      const known = qc.getQueryData<SkipTry>(queryKey);
      if (known) return known;
      const first: SkipTry = { key: crypto.randomUUID(), lost: false };
      qc.setQueryDefaults(queryKey, { gcTime: Infinity });
      qc.setQueryData(queryKey, first);
      return first;
    },
    setLost(instructionId: string, date: string, lost: boolean) {
      qc.setQueryData<SkipTry>(schedKeys.skip(instructionId, date), (old) => (old ? { ...old, lost } : old));
    },
  };
}

/** A payment for a later day that this visit scheduled. The contract has no list of these yet, so the app remembers them in memory only. */
export interface OnceScheduled {
  paymentId: string;
  who: string;
  amount: Money;
  scheduledFor: string;
}

export function useRememberScheduled() {
  const qc = useQueryClient();
  return (entry: OnceScheduled) =>
    qc.setQueryData<OnceScheduled[]>(schedKeys.once, (old) => [entry, ...(old ?? []).filter((o) => o.paymentId !== entry.paymentId)]);
}

export function useOnceScheduled() {
  return useQuery<OnceScheduled[]>({ queryKey: schedKeys.once, queryFn: () => [], staleTime: Infinity, gcTime: Infinity });
}

/** The server's current word on a scheduled payment: PENDING while it waits, then COMPLETED or REJECTED. */
export function useScheduledStatus(paymentId: string) {
  return useQuery<PaymentStatus, ApiError>({
    queryKey: ['payment', paymentId, 'scheduled'],
    queryFn: async () => (await fetchPayment(paymentId)).payment,
  });
}

export function useCancelScheduled() {
  const qc = useQueryClient();
  return useMutation<void, ApiError, { paymentId: string; idempotencyKey: string }>({
    mutationFn: async ({ paymentId, idempotencyKey }) => {
      const { error, response } = await paymentsApi.POST('/v1/payments/{paymentId}:cancel', {
        params: { path: { paymentId }, header: { 'Idempotency-Key': idempotencyKey } },
      });
      if (!response.ok) throw toApiError(error, response.status);
    },
    onSuccess: (_d, v) => qc.invalidateQueries({ queryKey: ['payment', v.paymentId, 'scheduled'] }),
  });
}
