package com.horus.bap.payments.config;

import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * The names of a payment type that share one kill switch (#650). An operator block on a payment type uses the same names.
 *
 * @param aliases other names of a payment type (key) and the name its orders are sent under (value); both are in
 *     {@code payments.v2.payment-types}. A type not listed, or mapped to itself, has a switch of its own
 * @param notSent payment types of the profile that no order uses; a switch or block on one is refused, because it would stop nothing
 */
@Validated
@ConfigurationProperties("payments.kill-switch")
record KillSwitchProperties(Map<String, String> aliases, Set<String> notSent) {

    KillSwitchProperties {
        aliases = aliases == null ? Map.of() : Map.copyOf(aliases);
        notSent = notSent == null ? Set.of() : Set.copyOf(notSent);
    }
}
