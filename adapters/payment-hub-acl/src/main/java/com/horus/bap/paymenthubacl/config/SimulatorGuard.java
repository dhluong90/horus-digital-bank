package com.horus.bap.paymenthubacl.config;

import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * Refuses to start when a simulator switch is on outside a simulator run (review of #366). The rule: a switch may be on
 * only when the backend is {@code simulated} <em>and</em> the Spring profile {@value #PROFILE} is active. A bank deploy
 * that copies the flag by mistake fails at startup instead of exposing calls that set balances or book money.
 */
@Configuration
class SimulatorGuard {

    static final String PROFILE = "simulator";
    static final String BACKEND = "acl.payment-hub.backend";
    static final List<String> SWITCHES = List.of("acl.payment-hub.simulated.control-enabled", "acl.payment-hub.simulated.core-link.enabled");

    @Bean
    Checked simulatorGuardChecked(Environment env) {
        check(env);
        return new Checked();
    }

    /** Marker bean: the switches were checked at startup. */
    record Checked() {
    }

    static void check(Environment env) {
        List<String> on = SWITCHES.stream().filter(k -> env.getProperty(k, Boolean.class, false)).toList();
        if (on.isEmpty()) {
            return;
        }
        if (!"simulated".equals(env.getProperty(BACKEND))) {
            throw new IllegalStateException(on + " may be on only with " + BACKEND + "=simulated; it is "
                    + env.getProperty(BACKEND) + ". Turn the simulator switches off.");
        }
        if (!env.acceptsProfiles(Profiles.of(PROFILE))) {
            throw new IllegalStateException(on + " may be on only with the Spring profile '" + PROFILE
                    + "' active (SPRING_PROFILES_ACTIVE=" + PROFILE + "). Turn the simulator switches off.");
        }
    }
}
