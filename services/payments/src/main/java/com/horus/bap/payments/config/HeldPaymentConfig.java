package com.horus.bap.payments.config;

import com.horus.bap.payments.adapter.out.persistence.JdbcHeldPaymentStore;
import com.horus.bap.payments.application.port.out.HeldPaymentStore;
import com.horus.bap.payments.application.service.HeldPaymentSteps;
import com.horus.bap.payments.application.service.HeldPaymentTimesService;
import java.time.Duration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The start and end of each hold for a check (#674): the store and the service, which is also the order's hold hook. */
@Configuration
@EnableConfigurationProperties(HeldPaymentProperties.class)
class HeldPaymentConfig {

    @Bean
    HeldPaymentStore heldPaymentStore(JdbcClient jdbc) {
        return new JdbcHeldPaymentStore(jdbc);
    }

    @Bean
    HeldPaymentTimesService heldPaymentTimes(HeldPaymentStore store, HeldPaymentProperties props, HeldPaymentSteps steps) {
        return new HeldPaymentTimesService(store, Duration.ofHours(props.expiryHours()), steps);
    }
}
