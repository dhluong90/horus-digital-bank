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
    record Answer(String status, String screeningRef, java.util.List<String> allRefs) {
        public Answer(String status, String screeningRef) {
            this(status, screeningRef, screeningRef == null || screeningRef.isEmpty() ? java.util.List.of() : java.util.List.of(screeningRef));
        }
    }

    /** The answer when a check could not be made after retries: nothing may release the payment (M6). */
    String NOT_SCREENED = "NOT_SCREENED";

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
     * Screens a bill payment (#317). A bill has no counterparty name typed by the customer, so the subject is the biller's registered
     * name, read from payments by {@code billerCode}; the bank screens its billers like any other creditor (no design or decision exempts
     * them). A biller that is unknown, inactive or has no name, or a lookup that fails, is {@code ERROR}: nothing is asked with an empty
     * name and nothing is cleared without a screening (the stage fails closed).
     */
    Answer screenBiller(String tenantId, String paymentId, String customerId, String billerCode, Money amount);

    /** The answer when a proxy or QR payment has no registered name to screen: nothing is asked and the stage rejects the order (it fails closed). */
    String NAME_UNAVAILABLE = "NAME_UNAVAILABLE";

    /**
     * Screens a PayNow proxy or SGQR payment (the QR resolves to a proxy, so both share this path). The channel only ever holds the masked
     * name, so the subject is the registered account name the hub returned at lookup, read from payments by {@code lookupId} and never
     * taken from the client. A lookup with no name is {@code NAME_UNAVAILABLE}; a lookup that cannot be read is {@code ERROR}. Nothing is
     * asked with an empty name and nothing is cleared without a screening.
     */
    Answer screenProxy(String tenantId, String paymentId, String customerId, String proxyLookupId, Money amount);

    /**
     * Screens an overseas payment's beneficiary (M6, #334, #335). The beneficiary's name and country are screened, and so is the
     * beneficiary's bank in its country, whatever {@code creditorAccountId} holds: an overseas creditor has none, and that never skips the
     * screening. Every identifier of the bank that is present (name, BIC, clearing code) is its own check. A missing name or country is
     * {@code ERROR}, so the stage rejects the order (it fails closed). A {@code TRUE_HIT} on any check stands. Otherwise, if any check
     * could not be made (after a retry), the answer is {@code NOT_SCREENED}, whatever the other checks said, so a payment whose
     * beneficiary was never screened cannot be released from a review of the bank. Then {@code POSSIBLE_HIT}, then {@code CLEAR}.
     * The answer carries every check's reference.
     */
    Answer screenOverseas(String tenantId, String paymentId, String customerId, String creditorName, java.util.Map<String, String> bankIdentifiers,
                          String creditorCountry, Money amount);
}
