package com.horus.bap.paymentprocess.application.port.out;

import com.horus.bap.paymentprocess.domain.model.OverseasCreditor;

/**
 * Makes the keyed digest an overseas order is bound to (ADR-0014), once, at accept. The key is the tenant's active key from the secret
 * store. With no key the digest cannot be made and the payment is not started: {@link DownstreamUnavailableException}, answered 503.
 */
public interface CreditorBinder {

    /** {@code OVERSEAS1:<kid>:<hex>} for this creditor, this payment and this payment type. */
    String bind(String tenantId, String paymentId, String paymentType, OverseasCreditor creditor);
}
