package com.horus.bap.coreacl.config;

import com.horus.bap.commons.web.Idempotency;
import com.horus.bap.coreacl.adapter.out.persistence.JdbcAnswerStore;
import com.horus.bap.coreacl.adapter.out.persistence.JdbcMessageLog;
import com.horus.bap.coreacl.adapter.out.simulated.AdvanceableClock;
import com.horus.bap.coreacl.adapter.out.simulated.SimulatedCore;
import com.horus.bap.coreacl.adapter.out.simulated.SimulatedCoreProperties;
import com.horus.bap.coreacl.application.port.out.CoreBackend;
import com.horus.bap.coreacl.application.service.CoreService;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@Configuration
@EnableConfigurationProperties({CoreAclProperties.class, SimulatedCoreProperties.class})
class CoreAclConfig {

    @Bean
    @ConditionalOnMissingBean
    Clock clock() {
        return new AdvanceableClock(); // the system clock until the simulator's control API moves it (#353)
    }

    /** The backend chosen by the bank profile ({@code acl.core.backend}); the MVP has only {@code simulated}. */
    @Bean
    @ConditionalOnProperty(prefix = "acl.core", name = "backend", havingValue = "simulated")
    SimulatedCore simulatedCore(SimulatedCoreProperties props, Clock clock) {
        return new SimulatedCore(props, clock);
    }

    @Bean
    CoreService coreService(CoreBackend backend, JdbcClient jdbc, ObjectMapper json, PlatformTransactionManager tm) {
        return new CoreService(backend, new JdbcMessageLog(jdbc), new JdbcAnswerStore(new Idempotency(jdbc, "cac_idempotency"), json),
                new TransactionTemplate(tm));
    }
}
