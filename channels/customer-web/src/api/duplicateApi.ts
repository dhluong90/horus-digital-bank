import { useMutation } from '@tanstack/react-query';
import { ApiError, paymentsApi, toApiError } from './client';

interface AnswerVars {
  paymentId: string;
  confirmed: boolean;
  idempotencyKey: string;
}

/** The answer to the repeat-payment warning. 202 means the answer arrived; the payment's own status says what happened next. */
export function useAnswerDuplicate() {
  return useMutation<void, ApiError, AnswerVars>({
    gcTime: 0,
    mutationFn: async ({ paymentId, confirmed, idempotencyKey }) => {
      const { error, response } = await paymentsApi.POST('/v1/payments/{paymentId}/duplicate-answer', {
        params: { path: { paymentId }, header: { 'Idempotency-Key': idempotencyKey } },
        body: { confirmed },
      });
      if (!response.ok) throw toApiError(error, response.status);
    },
  });
}

/** 409 (already answered or timed out) and 404 (the payment is gone) both mean the answer no longer matters: follow the payment's own status. */
export function answerIsSettled(e: unknown): boolean {
  return e instanceof ApiError && (e.problem.status === 409 || e.problem.status === 404);
}
