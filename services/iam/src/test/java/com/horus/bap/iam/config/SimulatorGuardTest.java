package com.horus.bap.iam.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.iam.application.port.out.StepUpProofVerifier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The demo step-up verifier exists only in a simulator run, and iam refuses to start without a real one (review H1 of #382). */
class SimulatorGuardTest {

    @Configuration
    @EnableConfigurationProperties(StepUpProperties.class)
    static class Probe {
        @Bean
        Resolved resolved(ObjectProvider<StepUpProofVerifier> verifiers) {
            return new Resolved(IamConfig.verifierOrFail(verifiers));
        }
    }

    record Resolved(StepUpProofVerifier verifier) {
    }

    final ApplicationContextRunner app = new ApplicationContextRunner()
            .withUserConfiguration(SimulatorGuard.class, IamConfig.SimulatedStepUp.class)
            .withPropertyValues("horus.iam.step-up.binding-key=test-binding-key-test-binding-key-0001");

    ApplicationContextRunner profile(String profile) {
        return app.withInitializer(ctx -> ctx.getEnvironment().setActiveProfiles(profile));
    }

    @Test
    void theDemoCodeUnderTheProdProfileRefusesToStart() {
        profile("prod").withPropertyValues(SimulatorGuard.CODE + "=246810")
                .run(ctx -> assertThat(ctx).hasFailed().getFailure().hasRootCauseMessage(
                        SimulatorGuard.CODE + " may be set only with the Spring profile 'simulator' active "
                                + "(SPRING_PROFILES_ACTIVE=simulator). Remove IAM_STEP_UP_SIMULATED_CODE."));
    }

    @Test
    void withoutTheSimulatorProfileAndWithoutABankVerifierIamRefusesToStart() {
        profile("prod").withUserConfiguration(Probe.class)
                .run(ctx -> assertThat(ctx).hasFailed().getFailure().rootCause().hasMessageStartingWith("No StepUpProofVerifier bean."));
    }

    @Test
    void theSimulatorProfileRegistersTheDemoVerifier() {
        profile("simulator").withUserConfiguration(Probe.class).withPropertyValues(SimulatorGuard.CODE + "=246810")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx.getBean(Resolved.class).verifier()).isInstanceOf(
                            com.horus.bap.iam.adapter.out.verifier.SimulatedProofVerifier.class);
                });
    }

    @Test
    void aBankVerifierStartsUnderAnyProfile() {
        StepUpProofVerifier bank = new StepUpProofVerifier() {
            @Override
            public Prepared prepare(Context context) {
                return new Prepared(null, null, java.util.Map.of());
            }

            @Override
            public void deliver(Context context, String deliveryPayload) {
            }

            @Override
            public boolean verify(String method, String proof, String storedState) {
                return false;
            }
        };
        profile("prod").withBean("bankVerifier", StepUpProofVerifier.class, () -> bank).withUserConfiguration(Probe.class)
                .run(ctx -> assertThat(ctx.getBean(Resolved.class).verifier()).isSameAs(bank));
    }
}
