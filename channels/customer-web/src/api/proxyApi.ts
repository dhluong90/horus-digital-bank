import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { ApiError, paymentsApi, toApiError } from './client';
import type { ProxyLookup, ProxyRegistration, ProxyRegistrationRequest } from './types';

export const proxyKeys = { registrations: ['proxy-registrations'] as const };

/** Payment method codes of the bank profile for the three kinds of PayNow proxy, and the QR. */
export const PROXY_METHODS = ['PAYNOW_MOBILE', 'PAYNOW_NRIC', 'PAYNOW_UEN'] as const;
export type ProxyMethod = (typeof PROXY_METHODS)[number];

/** A payment type the bank added by configuration that is paid like PayNow: its name, and the kinds of proxy it takes (#682). */
export interface ConfiguredType {
  type: string;
  name: string;
  proxyMethods: readonly ProxyMethod[];
}
export const QR_METHOD = 'SGQR';

/** Checks the name behind a proxy or a QR. Exactly one of `value` and `qrPayload`; the same key repeats the same answer. */
export async function createLookup(input: { method: string; value?: string; qrPayload?: string }, idempotencyKey: string): Promise<ProxyLookup> {
  const { data, error, response } = await paymentsApi.POST('/v1/payments/proxy-lookups', {
    body: input,
    params: { header: { 'Idempotency-Key': idempotencyKey } },
  });
  if (!data) throw toApiError(error, response.status);
  return data;
}

export function useRegistrations() {
  return useQuery<ProxyRegistration[], ApiError>({
    queryKey: proxyKeys.registrations,
    queryFn: async () => {
      const { data, error, response } = await paymentsApi.GET('/v1/payments/proxy-registrations');
      if (!data) throw toApiError(error, response.status);
      return data.registrations;
    },
  });
}

/** The step-up token is a variable here, so the cache must not keep it. */
export function useRegisterProxy() {
  const qc = useQueryClient();
  return useMutation<ProxyRegistration, ApiError, { body: ProxyRegistrationRequest; idempotencyKey: string }>({
    gcTime: 0,
    mutationFn: async ({ body, idempotencyKey }) => {
      const { data, error, response } = await paymentsApi.POST('/v1/payments/proxy-registrations', {
        body,
        params: { header: { 'Idempotency-Key': idempotencyKey } },
      });
      if (!data) throw toApiError(error, response.status);
      return data;
    },
    onSuccess: () => qc.invalidateQueries({ queryKey: proxyKeys.registrations }),
  });
}

export function useRemoveRegistration() {
  const qc = useQueryClient();
  return useMutation<void, ApiError, { registrationId: string; idempotencyKey: string }>({
    mutationFn: async ({ registrationId, idempotencyKey }) => {
      const { error, response } = await paymentsApi.DELETE('/v1/payments/proxy-registrations/{registrationId}', {
        params: { path: { registrationId }, header: { 'Idempotency-Key': idempotencyKey } },
      });
      if (!response.ok) throw toApiError(error, response.status);
    },
    onSuccess: () => qc.invalidateQueries({ queryKey: proxyKeys.registrations }),
  });
}
