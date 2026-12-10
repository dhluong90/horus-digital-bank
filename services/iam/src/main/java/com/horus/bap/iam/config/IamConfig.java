package com.horus.bap.iam.config;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.commons.web.Idempotency;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.Ulid;
import com.horus.bap.iam.adapter.out.persistence.JdbcDeviceStore;
import com.horus.bap.iam.adapter.out.persistence.JdbcStepUpJournal;
import com.horus.bap.iam.adapter.out.persistence.JdbcStepUpStore;
import com.horus.bap.iam.adapter.out.persistence.JdbcTransactions;
import com.horus.bap.iam.adapter.out.verifier.SimulatedProofVerifier;
import com.horus.bap.iam.application.port.in.DeviceQuery;
import com.horus.bap.iam.application.port.in.StepUpUseCase;
import com.horus.bap.iam.application.port.out.DeviceStore;
import com.horus.bap.iam.application.port.out.StepUpProofVerifier;
import com.horus.bap.iam.application.service.DeviceService;
import com.horus.bap.iam.application.service.StepUpPolicy;
import com.horus.bap.iam.application.service.StepUpService;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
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

    /** The demo verifier. A bank declares its own StepUpProofVerifier (SMS gateway, Keycloak passkey) to replace it. */
    @Bean
    @ConditionalOnMissingBean(StepUpProofVerifier.class)
    StepUpProofVerifier simulatedProofVerifier(StepUpProperties props) {
        return new SimulatedProofVerifier(props.simulated().code());
    }

    @Bean
    StepUpUseCase stepUpUseCase(JdbcClient jdbc, Outbox outbox, StepUpProofVerifier verifier, PlatformTransactionManager tm,
                                StepUpProperties p, Clock clock) {
        StepUpPolicy policy = new StepUpPolicy(p.challengeTtl(), p.tokenTtl(), p.maxAttempts(), p.rateWindow(),
                p.maxChallengesPerWindow(), p.actions(), p.methods());
        return new StepUpService(new JdbcStepUpStore(jdbc), new JdbcStepUpJournal(jdbc, outbox), verifier,
                new JdbcTransactions(new TransactionTemplate(tm)), policy, clock, Ulid::next);
    }
}
