package com.horus.bap.payments.application.service;

import com.horus.bap.commons.money.Money;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * What the bank profile decides for Payment Orders v2, as the service reads it from configuration.
 *
 * @param serviceLevels       payment type code to the hub service level it is submitted with; a type not listed is unknown
 * @param inactiveTypes       payment types that exist but are switched off
 * @param validUntil          receipt deadline per hub service level (D-083), from the moment of submission
 * @param defaultValidUntil   receipt deadline for a service level not listed
 * @param clockSkewGrace      grace after {@code validUntil} before a "not found" may be final
 * @param holdsAtChannel      true for pattern B: the channel places a hold through core-acl at authorisation (D-080)
 * @param holdTtl             how long a channel hold lives in the core before it expires by itself
 * @param holdReleaseLease    how long one replica owns a hold it is releasing before another may claim it again
 * @param nameCheckTypes      payment types whose profile says {@code nameCheck: REQUIRED} (#292)
 * @param proxyMethods        payment type to the PayNow kinds it takes (#695); a type not listed takes none
 * @param signatureRequiredFrom payment type to the amount from which payments itself refuses {@code :authorise} without the
 *                            customer's signed step-up (#381 S2); a type not listed leaves the decision to the orchestrator
 */
public record OrderV2Policy(Map<String, String> serviceLevels, Set<String> inactiveTypes, Map<String, Duration> validUntil,
                            Duration defaultValidUntil, Duration clockSkewGrace, boolean holdsAtChannel, Duration holdTtl,
                            Duration holdReleaseLease, Set<String> nameCheckTypes, Map<String, Money> signatureRequiredFrom,
                            Map<String, Set<String>> proxyMethods) {

    public OrderV2Policy {
        nameCheckTypes = Set.copyOf(nameCheckTypes);
        serviceLevels = Map.copyOf(serviceLevels);
        inactiveTypes = Set.copyOf(inactiveTypes);
        validUntil = Map.copyOf(validUntil);
        signatureRequiredFrom = Map.copyOf(signatureRequiredFrom);
        proxyMethods = Map.copyOf(proxyMethods);
    }

    /** A policy whose types take no PayNow payee. */
    public OrderV2Policy(Map<String, String> serviceLevels, Set<String> inactiveTypes, Map<String, Duration> validUntil,
                         Duration defaultValidUntil, Duration clockSkewGrace, boolean holdsAtChannel, Duration holdTtl,
                         Duration holdReleaseLease, Set<String> nameCheckTypes, Map<String, Money> signatureRequiredFrom) {
        this(serviceLevels, inactiveTypes, validUntil, defaultValidUntil, clockSkewGrace, holdsAtChannel, holdTtl, holdReleaseLease,
                nameCheckTypes, signatureRequiredFrom, Map.of());
    }

    /** A policy with signature floors and no name-check types. */
    public OrderV2Policy(Map<String, String> serviceLevels, Set<String> inactiveTypes, Map<String, Duration> validUntil,
                         Duration defaultValidUntil, Duration clockSkewGrace, boolean holdsAtChannel, Duration holdTtl,
                         Duration holdReleaseLease, Map<String, Money> signatureRequiredFrom) {
        this(serviceLevels, inactiveTypes, validUntil, defaultValidUntil, clockSkewGrace, holdsAtChannel, holdTtl, holdReleaseLease,
                Set.of(), signatureRequiredFrom);
    }

    /** A policy with no signature floor, for tests that do not exercise step-up. */
    public OrderV2Policy(Map<String, String> serviceLevels, Set<String> inactiveTypes, Map<String, Duration> validUntil,
                         Duration defaultValidUntil, Duration clockSkewGrace, boolean holdsAtChannel, Duration holdTtl,
                         Duration holdReleaseLease) {
        this(serviceLevels, inactiveTypes, validUntil, defaultValidUntil, clockSkewGrace, holdsAtChannel, holdTtl, holdReleaseLease,
                Set.of(), Map.of());
    }

    /**
     * Whether an order of this type and amount must carry the customer's signed step-up before it is authorised. The floor
     * mirrors the amount thresholds of the {@code pay-step-up} rule set, so a caller that skips {@code :request-authorisation}
     * cannot authorise a large payment unsigned. An amount in another currency than the floor's needs a signature (fail closed).
     */
    public boolean signatureRequired(String paymentType, Money amount) {
        Money floor = signatureRequiredFrom.get(paymentType);
        if (floor == null) {
            return false;
        }
        return !floor.currency().equals(amount.currency()) || amount.amount().compareTo(floor.amount()) >= 0;
    }

    public Optional<String> serviceLevel(String paymentType) {
        return Optional.ofNullable(serviceLevels.get(paymentType));
    }

    public boolean nameCheckRequired(String paymentType) {
        return nameCheckTypes.contains(paymentType);
    }

    /** True when the type lists this kind of PayNow payee; a type with no list takes none (#695). */
    /** The PayNow kinds the type lists, sorted; empty for a type with no list. */
    public java.util.List<String> proxyMethodsOf(String paymentType) {
        return proxyMethods.getOrDefault(paymentType, Set.of()).stream().sorted().toList();
    }

    public boolean takesProxyMethod(String paymentType, String method) {
        Set<String> kinds = proxyMethods.get(paymentType);
        return kinds != null && kinds.contains(method);
    }

    public Duration validUntilFor(String serviceLevel) {
        return validUntil.getOrDefault(serviceLevel, defaultValidUntil);
    }
}
