import { useQuery } from '@tanstack/react-query';
import { paymentsApi } from './client';
import { heldList, type HeldPayment } from './types';

export const heldKey = ['held-payments'] as const;

/**
 * The customer's payments held for a call-back (screens 26 and 27). A failed read lists nothing: the banner is a convenience,
 * and the hold itself is not lost. The list is read again whenever Home or Activity opens.
 */
export function useHeldPayments() {
  return useQuery<HeldPayment[]>({
    queryKey: heldKey,
    retry: false,
    queryFn: async () => {
      const { data } = await paymentsApi.GET('/v1/payments/held');
      return heldList(data);
    },
  });
}
