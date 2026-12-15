package com.horus.bap.payments.application.port.in;

import com.horus.bap.payments.domain.model.ScreeningExemption;
import java.util.List;

/** Records that payment-process exempted an own-account payment from name screening (D-110 condition 8). */
public interface ScreeningExemptionUseCase {

    record Record(String tenantId, String paymentId, String customerId, String debtorAccountId, String creditorAccountId, String ruleId,
                  List<String> ownAccountProducts, String actor, String correlationId) {
    }

    /**
     * Writes the audit row and the event once per payment; a retry returns the stored row. Refuses (422) when the order is not the
     * customer's own move between the two accounts, or its payment type cannot be an own-account credit.
     */
    ScreeningExemption record(Record command);
}
