package com.horus.bap.payments.domain.model;

import java.time.Instant;
import java.util.List;

/**
 * The immutable record that an own-account payment skipped name screening (D-110): who, which two accounts, which rule and which
 * product allow-list was in force.
 */
public record ScreeningExemption(String tenantId, String paymentId, String customerId, String debtorAccountId, String creditorAccountId,
                                 String paymentType, String screening, String ruleId, List<String> ownAccountProducts, String actor,
                                 String correlationId, Instant recordedAt) {

    public static final String EXEMPT_OWN_ACCOUNT = "EXEMPT_OWN_ACCOUNT";

    public ScreeningExemption {
        ownAccountProducts = ownAccountProducts == null ? List.of() : List.copyOf(ownAccountProducts);
    }
}
