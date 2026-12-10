package com.horus.bap.paymenthubacl.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** The simulator switches refuse to start outside a simulator run (review of #366). */
class SimulatorGuardTest {

    final ApplicationContextRunner app = new ApplicationContextRunner().withUserConfiguration(SimulatorGuard.class);

    ApplicationContextRunner profile(String profile) {
        return app.withInitializer(ctx -> ctx.getEnvironment().setActiveProfiles(profile));
    }

    @Test
    void aSwitchOnUnderTheProdProfileRefusesToStart() {
        for (String sw : SimulatorGuard.SWITCHES) {
            profile("prod").withPropertyValues("acl.payment-hub.backend=simulated", sw + "=true")
                    .run(ctx -> assertThat(ctx).hasFailed().getFailure().hasRootCauseMessage(
                            "[" + sw + "] may be on only with the Spring profile 'simulator' active (SPRING_PROFILES_ACTIVE=simulator). "
                                    + "Turn the simulator switches off."));
        }
    }

    @Test
    void aSwitchOnWithARealBackendRefusesToStartEvenUnderTheSimulatorProfile() {
        for (String sw : SimulatorGuard.SWITCHES) {
            profile("simulator").withPropertyValues("acl.payment-hub.backend=vendor-hub", sw + "=true")
                    .run(ctx -> assertThat(ctx).hasFailed());
        }
    }

    @Test
    void aSwitchStartsOnlyWithTheSimulatedBackendAndTheSimulatorProfile() {
        for (String sw : SimulatorGuard.SWITCHES) {
            profile("simulator").withPropertyValues("acl.payment-hub.backend=simulated", sw + "=true")
                    .run(ctx -> assertThat(ctx).hasNotFailed());
        }
    }

    @Test
    void withEverySwitchOffAnyProfileAndBackendStarts() {
        profile("prod").withPropertyValues("acl.payment-hub.backend=vendor-hub").run(ctx -> assertThat(ctx).hasNotFailed());
    }
}
