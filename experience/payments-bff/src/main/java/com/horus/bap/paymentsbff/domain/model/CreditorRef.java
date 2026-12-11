package com.horus.bap.paymentsbff.domain.model;

/**
 * The creditor reference of a payment order as {@code payments} rebuilds it for the step-up binding (ADR-0010,
 * {@code services/payments/README.md}, "Signing an order"): the account number, with {@code bankCode:} in front for an
 * account at another bank. The two must agree character for character, or iam refuses the token.
 */
public final class CreditorRef {

    private CreditorRef() {
    }

    public static String of(String accountNumber, String bankCode) {
        return bankCode == null || bankCode.isBlank() ? accountNumber : bankCode + ":" + accountNumber;
    }
}
