import { useQuery } from '@tanstack/react-query';
import { ApiError, paymentsApi, toApiError } from './client';
import type { components as P } from './generated/payments-bff';

export type Corridor = P['schemas']['OverseasCorridorList']['data'][number];
export type CorridorRoute = Corridor['routes'][number];
export type FxQuote = P['schemas']['FxQuote'];
export type FxQuoteRequest = P['schemas']['FxQuoteRequest'];
export type OverseasTracking = P['schemas']['OverseasTracking'];
export type OverseasCreditorView = P['schemas']['OverseasCreditorView'];

export const overseasKeys = {
  corridors: ['overseas', 'corridors'] as const,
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

/** The steps a payment abroad has passed, in the bank's words. */
export function useTracking(paymentId: string) {
  return useQuery<OverseasTracking, ApiError>({
    queryKey: overseasKeys.tracking(paymentId),
    queryFn: async () => {
      const { data, error, response } = await paymentsApi.GET('/v1/payments/{paymentId}/tracking', { params: { path: { paymentId } } });
      if (!data) throw toApiError(error, response.status);
      return data;
    },
  });
}
