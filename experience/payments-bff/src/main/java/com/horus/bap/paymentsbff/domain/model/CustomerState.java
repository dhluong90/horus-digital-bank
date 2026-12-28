package com.horus.bap.paymentsbff.domain.model;

import java.util.Map;

/**
 * The payment state a customer may see (#661). A payment that was not sent has one wording and a payment still in progress has one, so
 * two states of the payments service are shown as their ordinary neighbour. Every state that reaches a customer goes through here: the
 * answers of the payments service, the events behind the live updates, and the words the bank configured.
 */
public final class CustomerState {

    private static final Map<String, String> SHOWN_AS = Map.of("BLOCKED", "REJECTED", "PENDING_REVIEW", "VALIDATED");

    private CustomerState() {
    }

    /** The state to show: the ordinary neighbour of a state the customer does not see, else the state itself. */
    public static String of(String state) {
        return state == null ? null : SHOWN_AS.getOrDefault(state, state);
    }
}
