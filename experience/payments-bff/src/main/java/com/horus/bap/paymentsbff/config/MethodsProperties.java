package com.horus.bap.paymentsbff.config;

import jakarta.validation.constraints.NotEmpty;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * The ways to pay the app can offer, in the order the app shows them: each channel type of {@code createPayment} to the payments
 * payment type (a code of the bank profile's {@code paymentTypes}) that decides whether it is available. A new type reaches the app
 * by adding a line here, not code (#191, #340).
 *
 * @param channelTypes channel type to profile payment type; the order of the file is kept. A proxy type needs a payment
 *                     type no built-in or other proxy type has, because its name is the name of all payments of that payment type
 * @param proxyTypes   the channel types, each one a key of {@code channelTypes}, that are paid like {@code PAYNOW_PROXY}: the customer
 *                     sends the {@code lookupId} of a confirmed name check, no account and no QR. The payment type behind each one is
 *                     the process type of the bank profile (creditor kind PROXY). This is what lets a new PayNow type be paid by
 *                     configuration only (#340); {@code PAYNOW_PROXY} and {@code SGQR} stay built in and need no entry
 * @param names        the bank's own name of each proxy type, as the customer reads it on the Pay page, in Activity, on the receipt and
 *                     beside the limit (#682). Every proxy type needs one; a name for any other type is
 *                     not used, because the app has its own words for the built-in types
 * @param proxyMethods the kinds of PayNow proxy each proxy type takes: the {@code methods} of its payment type in the bank profile (#682).
 *                     Every proxy type needs at least one. The app offers only these; the order itself is not checked against them
 * @param directDebits whether the bank offers direct debits: {@code features.directDebits} of the bank profile. Off unless set (#681)
 */
@Validated
@ConfigurationProperties("payments-bff.methods")
public record MethodsProperties(@NotEmpty Map<String, String> channelTypes, Set<String> proxyTypes, Map<String, String> names,
                                Map<String, List<String>> proxyMethods, boolean directDebits) {

    /** The way a proxy type is paid, as the contract names it: like the built-in PayNow payment. */
    public static final String PAID_LIKE_PAYNOW = "PAYNOW_PROXY";
    private static final int MAX_NAME = 40;
    private static final Set<String> PAYNOW_KINDS = Set.of("PAYNOW_MOBILE", "PAYNOW_NRIC", "PAYNOW_UEN");

    private static final Set<String> BUILT_IN = Set.of("OWN_TRANSFER", "SG_FAST_ACCOUNT", "PAYNOW_PROXY", "SGQR", "BILL", "SG_SWIFT_OUT",
            "SG_XB_PAYNOW");
    /** Payment types of built-in payments that have no line in {@code channelTypes}: bills and transfers inside the bank. */
    private static final Set<String> BUILT_IN_PAYMENT_TYPES = Set.of("SG_BILL", "SG_INTERNAL_OWN", "SG_INTERNAL_THIRD_PARTY",
            "INTERNAL_TRANSFER");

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
        for (String t : proxyTypes) {
            requireOwnPaymentType(t, channelTypes, proxyTypes);
        }
        // A bank's own settings merge with the shipped maps but replace the shipped list, so a shipped name can outlive its proxy type.
        Map<String, String> named = new LinkedHashMap<>(names == null ? Map.of() : names);
        named.keySet().retainAll(proxyTypes);
        names = java.util.Collections.unmodifiableMap(named);
        for (String t : proxyTypes) {
            String name = names.get(t);
            if (name == null || name.isBlank() || name.length() > MAX_NAME) {
                throw new IllegalArgumentException("payments-bff.methods.names: '" + t + "' needs a name of 1 to " + MAX_NAME + " characters");
            }
        }
        Map<String, List<String>> kinds = new LinkedHashMap<>();
        for (String t : proxyTypes) {
            List<String> methods = proxyMethods == null ? null : proxyMethods.get(t);
            if (methods == null || methods.isEmpty() || !PAYNOW_KINDS.containsAll(methods)) {
                throw new IllegalArgumentException("payments-bff.methods.proxy-methods: '" + t + "' needs one or more of PAYNOW_MOBILE, "
                        + "PAYNOW_NRIC and PAYNOW_UEN, but has " + methods);
            }
            kinds.put(t, List.copyOf(methods));
        }
        proxyMethods = java.util.Collections.unmodifiableMap(kinds);
    }

    /**
     * The name of an added type is the name of every payment and limit of its payment type, so the payment type must be its own.
     * A channel type that is neither built in nor in {@code proxyTypes} names nothing and may share it: a shipped line stays in the
     * merged map after a bank leaves the type out.
     */
    private static void requireOwnPaymentType(String type, Map<String, String> channelTypes, Set<String> proxyTypes) {
        String paymentType = channelTypes.get(type);
        String other = channelTypes.entrySet().stream()
                .filter(e -> !e.getKey().equals(type) && e.getValue().equals(paymentType))
                .map(Map.Entry::getKey).filter(k -> BUILT_IN.contains(k) || proxyTypes.contains(k)).findFirst().orElse(null);
        if (other != null || BUILT_IN_PAYMENT_TYPES.contains(paymentType)) {
            throw new IllegalArgumentException("payments-bff.methods.channel-types: '" + type + "' needs a payment type of its own, but "
                    + paymentType + " is also the payment type of " + (other == null ? "a built-in payment" : "'" + other + "'"));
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

    /** The bank's name of a profile payment type it added, or null: the app then uses its own words. Limits use the same codes. */
    public String nameOfPaymentType(String paymentType) {
        return channelTypes.entrySet().stream().filter(e -> proxyTypes.contains(e.getKey()) && e.getValue().equals(paymentType))
                .map(e -> names.get(e.getKey())).findFirst().orElse(null);
    }
}
