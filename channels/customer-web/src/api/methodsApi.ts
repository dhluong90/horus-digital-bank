import { useQuery } from '@tanstack/react-query';
import { ApiError, paymentsApi, toApiError } from './client';

export interface PayMethod {
  type: string;
  available: boolean;
}

export const methodKeys = { list: ['pay-methods'] as const };

/** The ways to pay the bank allows for this customer's tenant, in the bank's display order (#191, #502). */
export function usePayMethods() {
  return useQuery<PayMethod[], ApiError>({
    queryKey: methodKeys.list,
    // The answer is not cached by the server; one pass per visit to the Pay tab is enough.
    staleTime: 30_000,
    retry: false,
    queryFn: async () => {
      const { data, error, response } = await paymentsApi.GET('/v1/payments/methods');
      if (!data) throw toApiError(error, response.status);
      return data.data;
    },
  });
}
