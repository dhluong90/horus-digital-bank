import { useQuery } from '@tanstack/react-query';
import { ApiError, paymentsApi, toApiError } from './client';
import type { components } from './generated/payments-bff';

/** A way to pay; a type the bank added by configuration also carries its name and the known way it is paid like (#682). */
export type PayMethod = components['schemas']['Method'];

export interface PayMethods {
  methods: PayMethod[];
  /** The bank offers direct debits (#681). */
  directDebitsOffered: boolean;
}

export const methodKeys = { list: ['pay-methods'] as const };

/** The ways to pay the bank allows for this customer's tenant, in the bank's display order (#191, #502). */
export function usePayMethods() {
  return useQuery<PayMethods, ApiError>({
    queryKey: methodKeys.list,
    // The answer is not cached by the server; one pass per visit to the Pay tab is enough.
    staleTime: 30_000,
    retry: false,
    queryFn: async () => {
      const { data, error, response } = await paymentsApi.GET('/v1/payments/methods');
      if (!data) throw toApiError(error, response.status);
      return { methods: data.data, directDebitsOffered: data.directDebitsOffered === true };
    },
  });
}
