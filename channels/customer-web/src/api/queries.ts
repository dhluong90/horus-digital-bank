import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { ApiError, customerApi, paymentsApi, SESSION_CLOSED, sessionEvents, toApiError } from './client';
import type { Home, PaymentRequest, PaymentStatus } from './types';

/** A payment read this short a while ago is not read again when another screen opens it. The stream tells of a change meanwhile. */
export const FRESH_MS = 3000;

export const keys = {
  home: ['home'] as const,
  accounts: ['accounts'] as const,
  payment: (id: string) => ['payment', id] as const,
};

/** The home read doubles as the session check: 401 means signed out. */
export function useHome() {
  return useQuery<Home, ApiError>({
    queryKey: keys.home,
    retry: false,
    queryFn: async () => {
      const { data, error, response } = await customerApi.GET('/v1/home');
      if (!data) throw toApiError(error, response.status);
      return data;
    },
  });
}

export function useAccounts(enabled = true) {
  return useQuery<Home['accounts'], ApiError>({
    queryKey: keys.accounts,
    enabled,
    queryFn: async () => {
      const { data, error, response } = await customerApi.GET('/v1/accounts');
      if (!data) throw toApiError(error, response.status);
      return data.data;
    },
  });
}

export function useSignIn() {
  return useMutation<void, ApiError, { username: string; password: string }>({
    mutationFn: async (body) => {
      const { error, response } = await customerApi.POST('/v1/sessions', { body });
      if (!response.ok) throw toApiError(error, response.status);
    },
  });
}

/** The customer wants to leave: the app drops everything at once and then asks the bank to end the session (`useSession`). */
export const signOut = (): void => void sessionEvents.dispatchEvent(new Event(SESSION_CLOSED));

const CLOSE_WITHIN_MS = 10_000;

/** Asks the bank to end the session. It has ended only when the bank says so, or does not know it any more; otherwise the cookie still opens the account. */
export async function closeSession(): Promise<{ ended: boolean; retryAfterSeconds: number }> {
  const late = new AbortController();
  const timer = setTimeout(() => late.abort(), CLOSE_WITHIN_MS);
  try {
    const { response } = await customerApi.DELETE('/v1/sessions/current', { signal: late.signal });
    return { ended: response.ok || response.status === 401, retryAfterSeconds: Number(response.headers.get('Retry-After')) || 0 };
  } catch {
    return { ended: false, retryAfterSeconds: 0 };
  } finally {
    clearTimeout(timer);
  }
}

export interface PaymentAccepted {
  paymentId: string;
  status: PaymentStatus['status'];
}

/** The caller mints the key once per intent and reuses it on retry, so a repeat never posts twice. */
export function useCreatePayment() {
  return useMutation<PaymentAccepted, ApiError, { body: PaymentRequest; idempotencyKey: string }>({
    mutationFn: async ({ body, idempotencyKey }) => {
      const { data, error, response } = await paymentsApi.POST('/v1/payments', {
        body,
        params: { header: { 'Idempotency-Key': idempotencyKey } },
      });
      if (!data) throw toApiError(error, response.status);
      return data;
    },
  });
}

export interface PolledPayment {
  payment: PaymentStatus;
  /** Seconds the server asked us to wait before the next read (Retry-After), if any. */
  retryAfterSeconds: number | null;
}

export async function fetchPayment(paymentId: string): Promise<PolledPayment> {
  const { data, error, response } = await paymentsApi.GET('/v1/payments/{paymentId}', {
    params: { path: { paymentId } },
  });
  if (!data) throw toApiError(error, response.status);
  const retry = Number(response.headers.get('Retry-After'));
  return { payment: data, retryAfterSeconds: Number.isFinite(retry) && retry > 0 ? retry : null };
}

export function useRefreshBalances() {
  const qc = useQueryClient();
  return () => Promise.all([qc.invalidateQueries({ queryKey: keys.home }), qc.invalidateQueries({ queryKey: keys.accounts })]);
}
