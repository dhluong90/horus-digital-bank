import { queryOptions, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { ApiError, paymentsApi, toApiError } from './client';
import { parsePayment } from './activityApi';
import { fetchPayment } from './queries';
import type { Money, PaymentStatus, StandingInstruction } from './types';

export const schedKeys = {
  plans: ['standing-instructions'] as const,
  listed: ['scheduled-payments'] as const,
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

/**
 * Skip the next payment of a plan, or stop the plan. Neither asks for step-up (D-122). One key per intent. A skip names the payment the
 * customer saw, so it never reaches the one after it. The answer's `cancelledOccurrence` is the payment that will not go.
 */
export function usePlanAction(action: PlanAction) {
  const qc = useQueryClient();
  return useMutation<StandingInstruction, ApiError, { instructionId: string; idempotencyKey: string; occurrence?: number | undefined }>({
    mutationFn: async ({ instructionId, idempotencyKey, occurrence }) => {
      const params = { path: { instructionId }, header: { 'Idempotency-Key': idempotencyKey } };
      const { data, error, response } =
        action === 'skip'
          ? await paymentsApi.POST('/v1/payments/standing-instructions/{instructionId}:skip', { params, ...(occurrence ? { body: { occurrence } } : {}) })
          : await paymentsApi.POST('/v1/payments/standing-instructions/{instructionId}:stop', { params });
      if (!data) throw toApiError(error, response.status);
      return data;
    },
    onSuccess: () => qc.invalidateQueries({ queryKey: schedKeys.plans }),
  });
}

/** A new amount for the payments of a plan still to come. A higher one needs the customer's one-time token (D-122). */
export function useChangePlanAmount() {
  const qc = useQueryClient();
  return useMutation<StandingInstruction, ApiError, { instructionId: string; amount: Money; idempotencyKey: string; stepUpToken?: string }>({
    mutationFn: async ({ instructionId, amount, idempotencyKey, stepUpToken }) => {
      const { data, error, response } = await paymentsApi.POST('/v1/payments/standing-instructions/{instructionId}:change-amount', {
        params: { path: { instructionId }, header: { 'Idempotency-Key': idempotencyKey } },
        body: { amount, ...(stepUpToken ? { stepUpToken } : {}) },
      });
      if (!data) throw toApiError(error, response.status);
      return data;
    },
    onSuccess: () => qc.invalidateQueries({ queryKey: schedKeys.plans }),
  });
}

/** One try at skipping a plan's payment of one date. */
export interface SkipTry {
  key: string;
  /** The number of the payment, as the plan showed it: the same key always goes out with the same request. */
  occurrence?: number | undefined;
  /** The last word on it is missing: it may have been done. */
  lost: boolean;
}

/**
 * One key for one payment of a plan, told by its date: the same date always goes out under the same key, however often its sheet is
 * opened. Kept in memory for this visit; signing out clears it.
 */
export function useSkipTries() {
  const qc = useQueryClient();
  return {
    of(instructionId: string, date: string, occurrence?: number): SkipTry {
      const queryKey = schedKeys.skip(instructionId, date);
      const known = qc.getQueryData<SkipTry>(queryKey);
      if (known) return known;
      const first: SkipTry = { key: crypto.randomUUID(), lost: false, occurrence };
      qc.setQueryDefaults(queryKey, { gcTime: Infinity });
      qc.setQueryData(queryKey, first);
      return first;
    },
    setLost(instructionId: string, date: string, lost: boolean) {
      qc.setQueryData<SkipTry>(schedKeys.skip(instructionId, date), (old) => (old ? { ...old, lost } : old));
    },
  };
}

/** A single payment for a later day. `day` is the working day it runs. */
export interface OnceScheduled {
  paymentId: string;
  who: string;
  amount: Money;
  day: string;
}

function parseOnce(v: unknown): OnceScheduled | undefined {
  const p = parsePayment(v);
  const day = (v as { runsOn?: unknown } | null)?.runsOn;
  if (!p?.amount || typeof day !== 'string') return undefined;
  return { paymentId: p.paymentId, who: p.payeeName ?? p.reference ?? '', amount: p.amount, day };
}

/** Every single payment that waits for its day, soonest first, on whichever device it was made. */
export function useListedScheduled() {
  return useQuery<OnceScheduled[], ApiError>({
    queryKey: schedKeys.listed,
    queryFn: async () => {
      const all: OnceScheduled[] = [];
      const seen = new Set<string>();
      let cursor: string | undefined;
      do {
        const { data, error, response } = await paymentsApi.GET('/v1/payments/scheduled', { params: { query: { limit: 100, ...(cursor ? { cursor } : {}) } } });
        if (!data) throw toApiError(error, response.status);
        const page = data as { data?: unknown; nextCursor?: unknown };
        if (Array.isArray(page.data)) all.push(...page.data.map(parseOnce).filter((o): o is OnceScheduled => o !== undefined));
        cursor = typeof page.nextCursor === 'string' && !seen.has(page.nextCursor) ? page.nextCursor : undefined;
        if (cursor) seen.add(cursor);
      } while (cursor);
      return all;
    },
  });
}

/**
 * After a schedule is made: Upcoming reads the bank's lists again. A single payment is also remembered for this visit, because the
 * list drops it on its day and the customer may still want to see how it went.
 */
export function useScheduleMade() {
  const qc = useQueryClient();
  return (entry: OnceScheduled | null) => {
    if (entry) {
      qc.setQueryDefaults(schedKeys.once, { gcTime: Infinity });
      qc.setQueryData<OnceScheduled[]>(schedKeys.once, (old) => [entry, ...(old ?? []).filter((o) => o.paymentId !== entry.paymentId)]);
    }
    void qc.invalidateQueries({ queryKey: schedKeys.listed });
    void qc.invalidateQueries({ queryKey: schedKeys.plans });
  };
}

/** The single payments made in this visit. */
export function useOnceScheduled() {
  return useQuery<OnceScheduled[]>({ queryKey: schedKeys.once, queryFn: () => [], staleTime: Infinity, gcTime: Infinity });
}

/** The server's current word on a scheduled payment: PENDING while it waits, then COMPLETED or REJECTED. */
export const scheduledStatusQuery = (paymentId: string) =>
  queryOptions<PaymentStatus, ApiError>({
    queryKey: ['payment', paymentId, 'scheduled'],
    queryFn: async () => (await fetchPayment(paymentId)).payment,
  });
export const useScheduledStatus = (paymentId: string) => useQuery(scheduledStatusQuery(paymentId));

export function useCancelScheduled() {
  const qc = useQueryClient();
  return useMutation<void, ApiError, { paymentId: string; idempotencyKey: string }>({
    mutationFn: async ({ paymentId, idempotencyKey }) => {
      const { error, response } = await paymentsApi.POST('/v1/payments/{paymentId}:cancel', {
        params: { path: { paymentId }, header: { 'Idempotency-Key': idempotencyKey } },
      });
      if (!response.ok) throw toApiError(error, response.status);
    },
    onSuccess: (_d, v) => {
      void qc.invalidateQueries({ queryKey: schedKeys.listed });
      return qc.invalidateQueries({ queryKey: ['payment', v.paymentId, 'scheduled'] });
    },
  });
}
