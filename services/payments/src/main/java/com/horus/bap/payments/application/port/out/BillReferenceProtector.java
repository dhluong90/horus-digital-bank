package com.horus.bap.payments.application.port.out;

/**
 * Keeps a customer's bill reference out of the database in clear (#310). A reference may be the number of the bank's own card, so the
 * order stores a sealed copy (kept only while the payment is in flight), a masked copy for display and a keyed blind index for the
 * duplicate check. Sealing is bound to the tenant, so a copy cannot be moved to another tenant's row.
 */
public interface BillReferenceProtector {

    /** The reference sealed under the configured key, for the in-flight payment only. */
    String seal(String tenantId, String reference);

    /** The reference back from {@link #seal}; throws {@link IllegalStateException} when the copy is not this tenant's or the key changed. */
    String open(String tenantId, String sealed);

    /** A keyed, one-way value: the same reference gives the same value, and nobody without the key can test a guessed card number. */
    String blindIndex(String tenantId, String reference);

    /** All but the last four characters starred, which is all that is kept for display and for the hub of a card or loan. */
    static String mask(String reference) {
        String r = reference == null ? "" : reference.trim();
        return r.length() <= 4 ? "****" : "*".repeat(r.length() - 4) + r.substring(r.length() - 4);
    }
}
