import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { ApiError, paymentsApi, toApiError } from './client';
import type { AddPayeeRequest, Participant, Payee, StepUpChallenge, StepUpVerified } from './types';

export const payKeys = {
  payees: ['payees'] as const,
  banks: ['fast-participants'] as const,
};

export function usePayees(enabled = true) {
  return useQuery<Payee[], ApiError>({
    queryKey: payKeys.payees,
    enabled,
    queryFn: async () => {
      const { data, error, response } = await paymentsApi.GET('/v1/payments/payees');
      if (!data) throw toApiError(error, response.status);
      return data.data;
    },
  });
}

/** The FAST banks the customer can pay; only active ones. */
export function useBanks() {
  return useQuery<Participant[], ApiError>({
    queryKey: payKeys.banks,
    staleTime: 5 * 60_000,
    queryFn: async () => {
      const { data, error, response } = await paymentsApi.GET('/v1/payments/fast-participants', { params: { query: { active: true } } });
      if (!data) throw toApiError(error, response.status);
      return data.data;
    },
  });
}

/** The name Harbour Bank holds for an account number. One identical 422 for anything that cannot be paid. */
export async function fetchHolderName(accountId: string): Promise<string> {
  const { data, error, response } = await paymentsApi.GET('/v1/payments/own-bank-accounts/{accountId}/holder-name', {
    params: { path: { accountId } },
  });
  if (!data) throw toApiError(error, response.status);
  return data.holderName;
}

/** An account payee (`accountNumber` and `bankCode`) or a PayNow payee (`proxyType` and `proxyValue`). */
export type AddPayeeInput = AddPayeeRequest;

/** A guarded write: the first call carries no token; the server answers STEP_UP_REQUIRED when it wants one. */
export interface Guarded<T> {
  input: T;
  idempotencyKey: string;
  stepUpToken?: string;
}

function guardHeaders(g: { idempotencyKey: string; stepUpToken?: string }) {
  return { 'Idempotency-Key': g.idempotencyKey, ...(g.stepUpToken ? { 'X-Step-Up-Token': g.stepUpToken } : {}) };
}

export function useAddPayee() {
  const qc = useQueryClient();
  return useMutation<Payee, ApiError, Guarded<AddPayeeInput>>({
    gcTime: 0, // the one-time step-up token is a variable; do not keep it in the cache
    mutationFn: async (g) => {
      const { data, error, response } = await paymentsApi.POST('/v1/payments/payees', {
        body: g.input,
        params: { header: guardHeaders(g) },
      });
      if (!data) throw toApiError(error, response.status);
      return data;
    },
    onSuccess: () => qc.invalidateQueries({ queryKey: payKeys.payees }),
  });
}

export function useRenamePayee() {
  const qc = useQueryClient();
  return useMutation<Payee, ApiError, Guarded<{ payeeId: string; name: string }>>({
    gcTime: 0, // the one-time step-up token is a variable; do not keep it in the cache
    mutationFn: async (g) => {
      const { data, error, response } = await paymentsApi.POST('/v1/payments/payees/{payeeId}:rename', {
        params: { path: { payeeId: g.input.payeeId }, header: guardHeaders(g) },
        body: { name: g.input.name },
      });
      if (!data) throw toApiError(error, response.status);
      return data;
    },
    onSuccess: () => qc.invalidateQueries({ queryKey: payKeys.payees }),
  });
}

export function useDeletePayee() {
  const qc = useQueryClient();
  return useMutation<Payee, ApiError, Guarded<{ payeeId: string }>>({
    gcTime: 0, // the one-time step-up token is a variable; do not keep it in the cache
    mutationFn: async (g) => {
      const { data, error, response } = await paymentsApi.DELETE('/v1/payments/payees/{payeeId}', {
        params: { path: { payeeId: g.input.payeeId }, header: guardHeaders(g) },
      });
      if (!data) throw toApiError(error, response.status);
      return data;
    },
    onSuccess: () => qc.invalidateQueries({ queryKey: payKeys.payees }),
  });
}

/** "Confirm it's you": start a step-up. Method is left to the bank's default. */
export async function startStepUp(action: string, binding: Record<string, string>, idempotencyKey: string): Promise<StepUpChallenge> {
  const { data, error, response } = await paymentsApi.POST('/v1/payments/step-ups', {
    body: { action, binding },
    params: { header: { 'Idempotency-Key': idempotencyKey } },
  });
  if (!data) throw toApiError(error, response.status);
  return data;
}

export async function verifyStepUp(challengeId: string, proof: string, idempotencyKey: string): Promise<StepUpVerified> {
  const { data, error, response } = await paymentsApi.POST('/v1/payments/step-ups/{challengeId}/verify', {
    params: { path: { challengeId }, header: { 'Idempotency-Key': idempotencyKey } },
    body: { proof },
  });
  if (!data) throw toApiError(error, response.status);
  return data;
}

/** Hands the verified token to a payment waiting in PENDING_AUTH. Resolves on 202. */
export async function sendPaymentStepUp(paymentId: string, stepUpToken: string, idempotencyKey: string): Promise<void> {
  const { error, response } = await paymentsApi.POST('/v1/payments/{paymentId}/step-up', {
    params: { path: { paymentId }, header: { 'Idempotency-Key': idempotencyKey } },
    body: { stepUpToken },
  });
  if (!response.ok) throw toApiError(error, response.status);
}
