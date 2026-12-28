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

/** The page does not wait longer than this for one try; the ways to pay the app knows are shown meanwhile. */
const READ_LIMIT_MS = 3_000;

/** The ways to pay the bank allows for this customer's tenant, in the bank's display order (#191, #502). */
export function usePayMethods() {
  return useQuery<PayMethods, ApiError>({
    queryKey: methodKeys.list,
    // The Pay tab reads it again on every visit (App); between visits nothing else needs to.
    staleTime: 30_000,
    // Once more when the bank could not answer; a refusal would only be repeated.
    retry: (failures, e) => failures < 1 && !(e instanceof ApiError && e.problem.status < 500),
    queryFn: async () => {
      const { data, error, response } = await paymentsApi.GET('/v1/payments/methods', { signal: AbortSignal.timeout(READ_LIMIT_MS) });
      if (!data) throw toApiError(error, response.status);
      return { methods: data.data, directDebitsOffered: data.directDebitsOffered === true };
    },
  });
}
