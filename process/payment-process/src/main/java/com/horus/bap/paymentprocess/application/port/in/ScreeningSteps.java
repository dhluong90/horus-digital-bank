package com.horus.bap.paymentprocess.application.port.in;

import com.horus.bap.commons.money.Money;

/** Application step of the sanctions screening stage in the {@code payment-order} process (#305). */
public interface ScreeningSteps {

    /**
     * What the screening said about the creditor.
     *
     * @param status       {@code CLEAR}, {@code POSSIBLE_HIT}, {@code TRUE_HIT}, {@code EXEMPT_OWN_ACCOUNT} (own account, not screened) or {@code ERROR}; an unreachable screening is {@code ERROR}
     * @param screeningRef the screening's own reference, empty when it gave none; it names the compliance review case on a hit
     */
    record Answer(String status, String screeningRef) {
    }

    /**
     * Screens an outbound payment's creditor. A move between two accounts that payments and the customer record both prove
     * belong to the paying customer alone (same customer, sole holder, personal product on a configured list, both accounts active
     * and unrestricted, customer active and unrestricted) has no counterparty to screen (D-110): no call is made and the answer is
     * {@code EXEMPT_OWN_ACCOUNT}, which rule SCR-OWN-ACCOUNT-EXEMPT lets through. Only an own or internal transfer can be exempt, and only
     * after payments has written the immutable audit record of the exemption; if that fails the payment is screened. Anything unproven, or a failed lookup, is screened.
     * The step never throws on an outage: a screening that cannot answer is {@code ERROR},
     * and the rule set rejects the order (the stage fails closed).
     */
    Answer screen(String tenantId, String paymentId, String paymentType, String debtorAccountId, String creditorAccountId, String creditorBankCode, String customerId, String creditorName, Money amount);

    /**
     * Screens an overseas payment's beneficiary (M6, #334, #335). The beneficiary's name and country are screened, and so is the
     * beneficiary's bank in its country, whatever {@code creditorAccountId} holds: an overseas creditor has none, and that never skips the
     * screening. A missing name or country is {@code ERROR}, so the stage rejects the order (it fails closed). The worst answer of the
     * checks stands: {@code TRUE_HIT}, then {@code POSSIBLE_HIT}, then {@code ERROR}, then {@code CLEAR}.
     */
    Answer screenOverseas(String tenantId, String paymentId, String customerId, String creditorName, String creditorBank,
                          String creditorCountry, Money amount);
}
