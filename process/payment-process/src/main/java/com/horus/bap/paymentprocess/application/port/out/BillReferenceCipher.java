package com.horus.bap.paymentprocess.application.port.out;

/**
 * Seals the customer's bill reference, which can be the number of the bank's own card, before the case table keeps it (#310). The
 * clear value lives only in memory while a step sends it to payments.
 */
public interface BillReferenceCipher {

    String seal(String tenantId, String paymentId, String reference);

    /** The reference back; throws {@link IllegalStateException} for a copy of another case or another key. */
    String open(String tenantId, String paymentId, String sealed);

    /** Whether the text is a sealed copy made by {@link #seal}. */
    boolean isSealed(String text);
}
