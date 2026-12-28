import { FRESH_MS } from './queries';
import { useQuery } from '@tanstack/react-query';
import { ApiError, paymentsApi, toApiError } from './client';
import type { components as P } from './generated/payments-bff';
import type { PaymentStatus } from './types';

export type Corridor = P['schemas']['OverseasCorridorList']['data'][number];
export type CorridorRoute = Corridor['routes'][number];
export type FxQuote = P['schemas']['FxQuote'];
export type FxQuoteRequest = P['schemas']['FxQuoteRequest'];
export type OverseasTracking = P['schemas']['OverseasTracking'];
export type OverseasCreditorView = P['schemas']['OverseasCreditorView'];

export const overseasKeys = {
  corridors: ['overseas', 'corridors'] as const,
  payment: (paymentId: string) => ['overseas', 'payment', paymentId] as const,
  tracking: (paymentId: string) => ['overseas', 'tracking', paymentId] as const,
};

/** Where and how the bank sends money abroad. The app draws only what the bank lists. */
export function useCorridors() {
  return useQuery<Corridor[], ApiError>({
    queryKey: overseasKeys.corridors,
    staleTime: 60_000,
    queryFn: async () => {
      const { data, error, response } = await paymentsApi.GET('/v1/payments/overseas/corridors');
      if (!data) throw toApiError(error, response.status);
      return data.data;
    },
  });
}

/** A firm rate for one payment. Never cached: every call is a new quote. */
export async function requestFxQuote(body: FxQuoteRequest): Promise<FxQuote> {
  const { data, error, response } = await paymentsApi.POST('/v1/payments/fx-quotes', { body });
  if (!data) throw toApiError(error, response.status);
  return data;
}

/** One payment abroad as the bank holds it: who gets it (masked), what they get, and the bank's words when it was refused. */
export function useOverseasPayment(paymentId: string, enabled = true) {
  return useQuery<PaymentStatus, ApiError>({
    queryKey: overseasKeys.payment(paymentId),
    staleTime: FRESH_MS,
    refetchOnWindowFocus: 'always',
    enabled,
    retry: false,
    queryFn: async () => {
      const { data, error, response } = await paymentsApi.GET('/v1/payments/{paymentId}', { params: { path: { paymentId } } });
      if (!data) throw toApiError(error, response.status);
      return data;
    },
  });
}

/** The steps a payment abroad has passed, in the bank's words. */
export function useTracking(paymentId: string, enabled = true) {
  return useQuery<OverseasTracking, ApiError>({
    enabled,
    queryKey: overseasKeys.tracking(paymentId),
    staleTime: FRESH_MS,
    refetchOnWindowFocus: 'always',
    queryFn: async () => {
      const { data, error, response } = await paymentsApi.GET('/v1/payments/{paymentId}/tracking', { params: { path: { paymentId } } });
      if (!data) throw toApiError(error, response.status);
      return data;
    },
  });
}
