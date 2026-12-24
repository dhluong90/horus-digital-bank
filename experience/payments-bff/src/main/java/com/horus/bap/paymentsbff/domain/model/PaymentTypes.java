package com.horus.bap.paymentsbff.domain.model;

import java.util.Map;
import java.util.Set;

/**
 * The channel type of a payment, from the payment type the bank profile gives it. The payment read and the live updates use the same
 * rule, so both name a payment the same way (#659).
 *
 * @param proxyPaymentTypes configured channel types paid like a PayNow proxy, each with the profile payment type behind it (#340)
 */
public record PaymentTypes(Map<String, String> proxyPaymentTypes) {

    public static final String OWN_TRANSFER = "OWN_TRANSFER";
    public static final String OTHER_BANK = "SG_FAST_ACCOUNT";
    public static final String PAYNOW_PROXY = "PAYNOW_PROXY";
    public static final String SGQR = "SGQR";
    /** The payment type of a PayNow proxy or SGQR payment; the channel types PAYNOW_PROXY and SGQR both map to it. */
    public static final String PROXY = "SG_P2P";
    /** The payment type of a bill, including the bank's own card or loan (#310). */
    public static final String BILL = "SG_BILL";
    public static final String INTERNAL = "INTERNAL_TRANSFER";
    private static final Set<String> AT_THIS_BANK = Set.of(INTERNAL, OWN_TRANSFER, "SG_INTERNAL_OWN", "SG_INTERNAL_THIRD_PARTY");

    /** True for a payment type that never leaves this bank. */
    public static boolean staysAtThisBank(String paymentType) {
        return AT_THIS_BANK.contains(paymentType);
    }

    /**
     * The channel type of a payment.
     *
     * @param scannedQr true when the customer scanned a QR to make it (#441)
     * @param ownAccounts true when there is no account at another bank
     */
    public String channelType(String paymentType, boolean scannedQr, boolean ownAccounts) {
        if (proxyPaymentTypes.containsValue(paymentType)) {
            return PAYNOW_PROXY; // a configured PayNow type reads back as a proxy payment: the list of read-back values is fixed
        }
        if (PROXY.equals(paymentType)) {
            return scannedQr ? SGQR : PAYNOW_PROXY;
        }
        if (BILL.equals(paymentType)) {
            return OTHER_BANK;
        }
        if (PaymentStatus.isOverseas(paymentType)) {
            return paymentType;
        }
        return ownAccounts ? OWN_TRANSFER : OTHER_BANK;
    }

    /**
     * The channel type a bank added by configuration, as {@code GET /v1/payments/methods} lists it, for a payment of that type; null for
     * every other payment. Two channel types over one payment type answer the first in the order of the configuration file. Read from the
     * configuration, so nothing names a bank's type in code.
     */
    public String configuredType(String paymentType) {
        return proxyPaymentTypes.entrySet().stream().filter(e -> e.getValue().equals(paymentType)).map(Map.Entry::getKey).findFirst()
                .orElse(null);
    }
}
