package com.horus.bap.payments.domain.model;

/**
 * The names shown on an operator block (#666). Each is null when it is not known: a block of an earlier release has none.
 *
 * @param partyMasked the customer's name, already masked; the full name is never kept
 * @param createdBy   the operator who asked, as the sign-in named them; the same for {@code approvedBy} and {@code liftedBy}
 */
public record BlockNames(String partyMasked, String createdBy, String approvedBy, String liftedBy) {

    public static final BlockNames NONE = new BlockNames(null, null, null, null);

    public BlockNames approvedBy(String name) {
        return new BlockNames(partyMasked, createdBy, name, liftedBy);
    }

    public BlockNames liftedBy(String name) {
        return new BlockNames(partyMasked, createdBy, approvedBy, name);
    }
}
