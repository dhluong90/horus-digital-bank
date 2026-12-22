package com.horus.bap.paymentprocess.application.port.out;

import java.util.Optional;

/**
 * The customer's reference with a biller, or the card number of the bank's own card, for a bill payment in flight. It is personal
 * data: it stays in the case and is read where it is sent, so the process variables and the logs never hold it.
 */
@FunctionalInterface
public interface BillReferences {

    Optional<String> find(String tenantId, String paymentId);
}
