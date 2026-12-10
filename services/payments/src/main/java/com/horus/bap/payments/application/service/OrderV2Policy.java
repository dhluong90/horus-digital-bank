package com.horus.bap.payments.application.service;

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
 */
public record OrderV2Policy(Map<String, String> serviceLevels, Set<String> inactiveTypes, Map<String, Duration> validUntil,
                            Duration defaultValidUntil, Duration clockSkewGrace, boolean holdsAtChannel, Duration holdTtl,
                            Duration holdReleaseLease, Set<String> nameCheckTypes) {

    public OrderV2Policy(Map<String, String> serviceLevels, Set<String> inactiveTypes, Map<String, Duration> validUntil,
                         Duration defaultValidUntil, Duration clockSkewGrace, boolean holdsAtChannel, Duration holdTtl,
                         Duration holdReleaseLease) {
        this(serviceLevels, inactiveTypes, validUntil, defaultValidUntil, clockSkewGrace, holdsAtChannel, holdTtl, holdReleaseLease,
                Set.of());
    }

    public OrderV2Policy {
        nameCheckTypes = Set.copyOf(nameCheckTypes);
        serviceLevels = Map.copyOf(serviceLevels);
        inactiveTypes = Set.copyOf(inactiveTypes);
        validUntil = Map.copyOf(validUntil);
    }

    public Optional<String> serviceLevel(String paymentType) {
        return Optional.ofNullable(serviceLevels.get(paymentType));
    }

    public boolean nameCheckRequired(String paymentType) {
        return nameCheckTypes.contains(paymentType);
    }

    public Duration validUntilFor(String serviceLevel) {
        return validUntil.getOrDefault(serviceLevel, defaultValidUntil);
    }
}
