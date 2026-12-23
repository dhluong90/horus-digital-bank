package com.horus.bap.payments.application.port.out;

/**
 * The one question repair may ask the hub: what is the status of this order. Narrower than {@link PaymentHub} on purpose: the repair
 * queue has no way to submit, so it cannot send an order again (D-082). Called outside any transaction.
 */
public interface HubStatusReads {

    /** @throws PaymentHub.HubDown when the hub or its link is unavailable; nothing changed */
    PaymentHub.StatusAnswer status(String tenantId, String endToEndId);
}
