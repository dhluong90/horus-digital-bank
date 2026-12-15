package com.horus.bap.paymentprocess.application.port.out;

import java.util.List;

/**
 * The audit of an own-account screening exemption, kept by payments (D-110 condition 8). The call is idempotent per payment. It throws
 * when payments refuses or cannot be reached; the caller then screens instead of exempting.
 */
public interface ScreeningExemptionGateway {

    void record(String tenantId, String idempotencyKey, String paymentId, String customerId, String debtorAccountId,
                String creditorAccountId, String ruleId, List<String> ownAccountProducts);
}
