package com.horus.bap.paymentsbff.config;

import jakarta.validation.constraints.NotEmpty;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * The ways to pay the app can offer, in the order the app shows them: each channel type of {@code createPayment} to the payments
 * payment type (a code of the bank profile's {@code paymentTypes}) that decides whether it is available. A new type reaches the app
 * by adding a line here, not code (#191, #340).
 *
 * @param channelTypes channel type to profile payment type; the order of the file is kept
 * @param proxyTypes   the channel types, each one a key of {@code channelTypes}, that are paid like {@code PAYNOW_PROXY}: the customer
 *                     sends the {@code lookupId} of a confirmed name check, no account and no QR. The payment type behind each one is
 *                     the process type of the bank profile (creditor kind PROXY). This is what lets a new PayNow type be paid by
 *                     configuration only (#340); {@code PAYNOW_PROXY} and {@code SGQR} stay built in and need no entry
 */
@Validated
@ConfigurationProperties("payments-bff.methods")
public record MethodsProperties(@NotEmpty Map<String, String> channelTypes, Set<String> proxyTypes) {

    private static final Set<String> BUILT_IN = Set.of("OWN_TRANSFER", "SG_FAST_ACCOUNT", "PAYNOW_PROXY", "SGQR", "BILL", "SG_SWIFT_OUT",
            "SG_XB_PAYNOW");

    public MethodsProperties {
        channelTypes = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(channelTypes));
        proxyTypes = proxyTypes == null ? Set.of() : Set.copyOf(proxyTypes);
        for (String t : proxyTypes) {
            if (!channelTypes.containsKey(t)) {
                throw new IllegalArgumentException("payments-bff.methods.proxy-types: '" + t + "' is not a channel type");
            }
            if (BUILT_IN.contains(t)) {
                throw new IllegalArgumentException("payments-bff.methods.proxy-types: '" + t + "' is a built-in type and needs no entry");
            }
        }
    }

    /** True when the app may send this channel type: a built-in type or a configured channel type. Anything else is refused at the edge. */
    public boolean isKnownType(String type) {
        return BUILT_IN.contains(type) || channelTypes.containsKey(type);
    }

    /** The profile payment type behind each configured proxy channel type. */
    public Map<String, String> proxyPaymentTypes() {
        Map<String, String> out = new LinkedHashMap<>();
        proxyTypes.forEach(t -> out.put(t, channelTypes.get(t)));
        return java.util.Collections.unmodifiableMap(out);
    }
}
