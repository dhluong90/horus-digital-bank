import { useQuery } from '@tanstack/react-query';
import { ApiError, paymentsApi, toApiError } from './client';
import type { Biller, BillerFigures } from './types';

export const billKeys = { billers: ['billers'] as const };

/** The billers the customer can pay, and the bank's own card and loan as billers too. */
export function useBillers() {
  return useQuery<Biller[], ApiError>({
    queryKey: billKeys.billers,
    staleTime: 60_000,
    queryFn: async () => {
      const { data, error, response } = await paymentsApi.GET('/v1/payments/billers');
      if (!data) throw toApiError(error, response.status);
      return data.data;
    },
  });
}

/** Resolves when the reference fits the biller. A wrong format and a wrong check digit are the same refusal. */
export async function checkBillReference(billerCode: string, reference: string): Promise<void> {
  const { error, response } = await paymentsApi.POST('/v1/payments/billers/{billerCode}:check-reference', {
    params: { path: { billerCode } },
    body: { reference },
  });
  if (!response.ok) throw toApiError(error, response.status);
}

/** What the processor returned for the customer's own card or loan; null when it returned nothing (D-114). */
export async function readBillerFigures(billerCode: string, reference: string): Promise<BillerFigures | null> {
  const { data, error, response } = await paymentsApi.POST('/v1/payments/billers/{billerCode}:read-figures', {
    params: { path: { billerCode } },
    body: { reference },
  });
  if (response.status === 204) return null;
  if (!data) throw toApiError(error, response.status);
  return data;
}
