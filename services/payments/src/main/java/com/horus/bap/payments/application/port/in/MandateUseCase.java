package com.horus.bap.payments.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.domain.model.Mandate;
import com.horus.bap.payments.domain.model.MandateDebit;
import java.util.List;

/**
 * The customer's GIRO direct debits (#313, #314): see the requests and the mandates held at the hub, approve or reject a
 * request, change the limit and cancel. The customer is always the authenticated one; a mandate of another customer is
 * {@code 404 MANDATE_NOT_FOUND}, exactly as an unknown one. Approving, raising the limit and cancelling need the customer's
 * step-up; lowering the limit and rejecting do not (D-112).
 */
public interface MandateUseCase {

    /** A mandate with what the customer needs beside it. {@code cancelling} is true while a cancel the customer asked for is not yet confirmed. */
    record View(Mandate mandate, boolean cancelling, List<MandateDebit> recentDebits) {
    }

    List<View> list(String tenantId, String customerId);

    View get(String tenantId, String customerId, String mandateId);

    /** Needs a step-up token; the limit is at most the organisation's request. */
    View approve(String tenantId, String customerId, String key, String mandateId, Money perDebitLimit, String stepUpToken,
                 String correlationId);

    View reject(String tenantId, String customerId, String key, String mandateId, String correlationId);

    /** A limit at or below the current one needs no step-up; a higher one needs a token. Never above the request. */
    View setLimit(String tenantId, String customerId, String key, String mandateId, Money perDebitLimit, String stepUpToken,
                  String correlationId);

    /** Needs a step-up token. Cancelling a mandate already cancelled is a no-op. */
    View cancel(String tenantId, String customerId, String key, String mandateId, String stepUpToken, String correlationId);
}
