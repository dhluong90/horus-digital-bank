package com.horus.bap.payments.application.service;

import com.horus.bap.commons.web.ProblemException;
import java.util.Set;

/**
 * Who may not decide, for every operator control. The role itself is checked at the controller ({@code @opsAccess.checker}); this is the rest:
 * never the person who asked, and never on one's own account.
 */
public final class FourEyes {

    private FourEyes() {
    }

    /** {@code FOUR_EYES_REQUIRED} when the person who asked is the one who decides. */
    public static void requireOther(String askedBy, String actor, String message) {
        if (askedBy.equals(actor)) {
            throw new FourEyesViolation(message);
        }
    }

    /**
     * {@code FOUR_EYES_REQUIRED} when the operator is the customer concerned, {@code FOUR_EYES_IDENTITY_UNKNOWN} when the token does not say.
     *
     * @param partyId the customer concerned; null for none
     * @param linkedCustomerIds the customer numbers the operator holds; empty for none, null when the token does not say
     */
    public static void requireNotOwnAccount(String partyId, Set<String> linkedCustomerIds) {
        if (linkedCustomerIds == null) {
            throw new ProblemException(403, "FOUR_EYES_IDENTITY_UNKNOWN", "Four-eyes identity unknown",
                "The operator's token does not say which customer identities the operator holds, so the decision is refused.");
        }
        if (partyId != null && linkedCustomerIds.contains(partyId)) {
            throw new FourEyesViolation("Another operator must decide for this customer");
        }
    }
}
