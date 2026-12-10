package com.horus.bap.iam.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * Refuses to start when the simulated step-up code is set outside a simulator run (review of #382, the #366 pattern).
 * A bank deploy that copies the demo code by mistake fails at startup instead of letting one static code pass step-up
 * for every customer.
 */
@Configuration
public class SimulatorGuard {

    public static final String PROFILE = "simulator";
    static final String CODE = "horus.iam.step-up.simulated.code";

    @Bean
    Checked stepUpSimulatorGuardChecked(Environment env) {
        check(env);
        return new Checked();
    }

    /** Marker bean: the simulator settings were checked at startup. */
    record Checked() {
    }

    static void check(Environment env) {
        String code = env.getProperty(CODE);
        if (code != null && !code.isBlank() && !env.acceptsProfiles(Profiles.of(PROFILE))) {
            throw new IllegalStateException(CODE + " may be set only with the Spring profile '" + PROFILE
                    + "' active (SPRING_PROFILES_ACTIVE=" + PROFILE + "). Remove IAM_STEP_UP_SIMULATED_CODE.");
        }
    }
}
