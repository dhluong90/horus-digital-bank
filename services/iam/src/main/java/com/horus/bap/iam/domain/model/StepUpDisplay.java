package com.horus.bap.iam.domain.model;

/**
 * What the customer is shown out of band when the method can show it (dynamic linking): the amount and the masked payee.
 * Built by the server from the action, never typed by the app. Passed to the method; not stored.
 *
 * @param currency    ISO 4217 code, or null when the action moves no money
 * @param amountMinor amount in minor units, or null when the action moves no money
 * @param payee       masked payee or proxy, for example "DBS ****6789"
 */
public record StepUpDisplay(String currency, Long amountMinor, String payee) {

    public static final StepUpDisplay NONE = new StepUpDisplay(null, null, null);

    public StepUpDisplay {
        if ((currency == null) != (amountMinor == null)) {
            throw new IllegalArgumentException("currency and amount go together");
        }
        if (currency != null && !currency.matches("[A-Z]{3}")) {
            throw new IllegalArgumentException("currency must be an ISO 4217 code");
        }
        if (amountMinor != null && amountMinor <= 0) {
            throw new IllegalArgumentException("amount must be greater than zero");
        }
        if (payee != null && (payee.isBlank() || payee.length() > 140)) {
            throw new IllegalArgumentException("payee must be 1 to 140 characters");
        }
    }
}
