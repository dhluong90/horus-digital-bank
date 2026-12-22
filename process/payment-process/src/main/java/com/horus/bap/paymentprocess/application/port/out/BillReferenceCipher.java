package com.horus.bap.paymentprocess.application.port.out;

/**
 * Seals the customer's bill reference, which can be the number of the bank's own card, before the case table keeps it (#310). The
 * clear value lives only in memory while a step sends it to payments.
 */
public interface BillReferenceCipher {

    String seal(String tenantId, String paymentId, String reference);

    /** The reference back; throws {@link IllegalStateException} for a copy of another case or another key. */
    String open(String tenantId, String paymentId, String sealed);

    /**
     * A keyed fingerprint (hex HMAC-SHA-256 under a key derived from this cipher's secret, separate from the sealing key) of a value that is
     * personal data, for a request fingerprint that must not let anyone who reads it guess the value, as a plain hash of a short account
     * number would. The same tenant and value give the same text.
     */
    String fingerprint(String tenantId, String value);

    /** Whether the text is a sealed copy made by {@link #seal}. */
    boolean isSealed(String text);
}
