package com.horus.bap.payments.config;

import com.horus.bap.payments.adapter.in.scheduler.LimitExpirySweepJob;
import com.horus.bap.payments.application.port.out.LimitStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.application.service.LimitExpirySweeper;
import com.horus.bap.payments.application.service.LimitService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Expiry sweep of daily-limit reservations (#160): the sweeper, and the scheduled job unless switched off. */
@Configuration
@EnableConfigurationProperties(LimitSweepProperties.class)
class LimitSweepConfig {

    @Bean
    LimitExpirySweeper limitExpirySweeper(LimitStore store, LimitService limits, Transactions tx) {
        return new LimitExpirySweeper(store, limits, tx);
    }

    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(prefix = "payments.limits.expiry-sweep", name = "enabled", havingValue = "true", matchIfMissing = true)
    static class Job {
        @Bean
        LimitExpirySweepJob limitExpirySweepJob(LimitExpirySweeper sweeper, LimitSweepProperties p) {
            return new LimitExpirySweepJob(sweeper, p.batch());
        }
    }
}
