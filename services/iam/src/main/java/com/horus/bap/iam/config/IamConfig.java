package com.horus.bap.iam.config;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.commons.web.Idempotency;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.Ulid;
import com.horus.bap.iam.adapter.out.crypto.HmacStepUpHasher;
import com.horus.bap.iam.adapter.out.persistence.JdbcDeviceStore;
import com.horus.bap.iam.adapter.out.persistence.JdbcStepUpJournal;
import com.horus.bap.iam.adapter.out.persistence.JdbcStepUpStore;
import com.horus.bap.iam.adapter.out.persistence.JdbcTransactions;
import com.horus.bap.iam.adapter.out.verifier.SimulatedProofVerifier;
import com.horus.bap.iam.application.port.in.DeviceQuery;
import com.horus.bap.iam.application.port.in.StepUpUseCase;
import com.horus.bap.iam.application.port.out.DeviceStore;
import com.horus.bap.iam.application.port.out.StepUpMetrics;
import com.horus.bap.iam.application.port.out.StepUpProofVerifier;
import com.horus.bap.iam.application.service.DeviceService;
import com.horus.bap.iam.application.service.StepUpPolicy;
import com.horus.bap.iam.application.service.StepUpService;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@Configuration
@EnableConfigurationProperties(StepUpProperties.class)
class IamConfig {

    @Bean
    DeviceStore deviceStore(JdbcClient jdbc) {
        return new JdbcDeviceStore(jdbc);
    }

    @Bean
    DeviceQuery deviceQuery(DeviceStore store) {
        return new DeviceService(store);
    }

    @Bean
    @ConditionalOnMissingBean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    IdempotentExecutor idempotentExecutor(JdbcClient jdbc, PlatformTransactionManager tm, ObjectMapper json) {
        return new IdempotentExecutor(new Idempotency(jdbc, "iam_idempotency"), new TransactionTemplate(tm), json);
    }

    /** The demo verifier, only in a simulator run (SimulatorGuard refuses the demo code anywhere else). */
    @Configuration
    @Profile(SimulatorGuard.PROFILE)
    static class SimulatedStepUp {
        @Bean
        StepUpProofVerifier simulatedProofVerifier(StepUpProperties props) {
            return new SimulatedProofVerifier(props.simulated().code());
        }
    }

    static StepUpProofVerifier verifierOrFail(ObjectProvider<StepUpProofVerifier> verifiers) {
        StepUpProofVerifier verifier = verifiers.getIfAvailable();
        if (verifier == null) {
            throw new IllegalStateException("No StepUpProofVerifier bean. Declare the bank's step-up method (SMS gateway, "
                    + "Keycloak passkey), or run the demo with SPRING_PROFILES_ACTIVE=" + SimulatorGuard.PROFILE + ".");
        }
        return verifier;
    }

    /** Outside the simulator profile a bank must declare its own StepUpProofVerifier; iam refuses to start without one. */
    @Bean
    StepUpUseCase stepUpUseCase(JdbcClient jdbc, Outbox outbox, ObjectProvider<StepUpProofVerifier> verifiers,
                                PlatformTransactionManager tm, StepUpProperties p, Clock clock,
                                ObjectProvider<MeterRegistry> meters) {
        StepUpProofVerifier verifier = verifierOrFail(verifiers);
        StepUpPolicy policy = new StepUpPolicy(p.challengeTtl(), p.tokenTtl(), p.maxAttempts(), p.rateWindow(),
                p.maxChallengesPerWindow(), p.lockoutWindow(), p.maxLockedChallenges(), p.actions(), p.methods(), p.amountBoundActions(), p.currencyFact(), p.amountFact());
        MeterRegistry registry = meters.getIfAvailable();
        StepUpMetrics metrics = registry == null ? StepUpMetrics.NONE
                : () -> registry.counter("iam.step-up.refused-starts.not-audited").increment();
        return new StepUpService(new JdbcStepUpStore(jdbc), new JdbcStepUpJournal(jdbc, outbox), verifier,
                new HmacStepUpHasher(p.bindingKey()), new JdbcTransactions(new TransactionTemplate(tm)), policy, metrics, clock, Ulid::next);
    }
}
