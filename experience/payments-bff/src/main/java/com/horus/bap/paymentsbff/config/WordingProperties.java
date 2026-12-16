package com.horus.bap.paymentsbff.config;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * What the customer reads about a payment while it is on its way (#318). A line for every order state of the payments service, and
 * {@code ROUTED_PENDING} for an order the hub reports pending. The wording is the bank's: a state without a line gets
 * {@link #fallback}. No line may name a cause such as scam, fraud or risk (D-105); an order that is only checked or pending says
 * what it is and that nobody needs to pay again.
 *
 * @param states state (or ROUTED_PENDING) to the line shown
 */
@Validated
@ConfigurationProperties("payments-bff.wording")
public record WordingProperties(Map<String, Line> states) {

    /** One state's words: a headline of a few words and one sentence of detail. */
    public record Line(String headline, String detail) {
    }

    public static final Line DEFAULT_FALLBACK = new Line("Working on it", "We will tell you as soon as there is news. You do not need to do anything.");

    public WordingProperties {
        Map<String, Line> m = new LinkedHashMap<>(defaults());
        if (states != null) {
            m.putAll(states);
        }
        states = Map.copyOf(m);
    }

    public Line lineFor(String state, boolean pending) {
        if (pending && "ROUTED".equals(state) && states.containsKey("ROUTED_PENDING")) {
            return states.get("ROUTED_PENDING");
        }
        return states.getOrDefault(state, DEFAULT_FALLBACK);
    }

    private static Map<String, Line> defaults() {
        Map<String, Line> d = new LinkedHashMap<>();
        Line checking = new Line("Checking your payment", "We are checking it before it goes. No money has moved yet.");
        for (String s : new String[] {"SCHEDULED", "INITIATED", "VALIDATED", "AUTHORISED"}) {
            d.put(s, checking);
        }
        d.put("PENDING_AUTH", new Line("Waiting for you", "Confirm it is you to send this payment."));
        d.put("PENDING_REVIEW", new Line("Checking your payment", "It is taking a little longer. We will tell you when it is done. No money has moved yet."));
        d.put("BLOCKED", new Line("On hold", "This payment is on hold. Nothing was sent. Contact us if you need help."));
        d.put("EXPIRED", new Line("Timed out", "You did not confirm in time. Nothing was sent and no money moved."));
        d.put("REJECTED", new Line("Not sent", "The payment was not sent and no money moved."));
        d.put("ROUTED", new Line("On its way", "The payment network has it. This usually takes a few seconds."));
        d.put("ROUTED_PENDING", new Line("Pending", "The receiving bank has not confirmed it yet. The money is set aside; do not pay again. We will tell you when it settles."));
        d.put("SENT", new Line("On its way", "The payment network has it. This usually takes a few seconds."));
        d.put("SETTLED", new Line("Sent", "The money reached the receiving bank."));
        d.put("FAILED", new Line("Not sent", "The payment could not be completed. No money moved."));
        d.put("UNKNOWN", new Line("Checking your payment", "We are confirming where it stands. Do not pay again; we will tell you as soon as we know."));
        d.put("RETURNED", new Line("It came back", "The receiving bank sent it back. The money is back in your account."));
        return d;
    }
}
