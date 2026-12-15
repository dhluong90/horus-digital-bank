package com.horus.bap.paymentprocess.application.port.in;

import com.horus.bap.commons.money.Money;

/** Application step of the sanctions screening stage in the {@code payment-order} process (#305). */
public interface ScreeningSteps {

    /**
     * What the screening said about the creditor.
     *
     * @param status       {@code CLEAR}, {@code POSSIBLE_HIT}, {@code TRUE_HIT}, {@code NONE} (not screened) or {@code ERROR}; an unreachable screening is {@code ERROR}
     * @param screeningRef the screening's own reference, empty when it gave none; it names the compliance review case on a hit
     */
    record Answer(String status, String screeningRef) {
    }

    /**
     * Screens an outbound payment's creditor. A move between the customer's own accounts has no counterparty to screen, so no
     * call is made and the answer is {@code NONE}; the {@code pay-screening} rule SCR-OWN-TRANSFER-SKIP lets it through (#309).
     * The step never throws on an outage: a screening that cannot answer is {@code ERROR},
     * and the rule set rejects the order (the stage fails closed).
     */
    Answer screen(String tenantId, String paymentId, String paymentType, String customerId, String creditorName, Money amount);
}
