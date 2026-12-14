package com.horus.bap.paymentprocess.config;

import com.horus.bap.paymentprocess.adapter.in.process.DuplicateProcessSteps;
import com.horus.bap.paymentprocess.adapter.out.http.DownstreamProperties;
import com.horus.bap.paymentprocess.adapter.out.http.RestDuplicateLookup;
import com.horus.bap.paymentprocess.adapter.out.persistence.JdbcDuplicatePrompts;
import com.horus.bap.paymentprocess.application.port.in.DuplicateSteps;
import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.port.out.DuplicateLookup;
import com.horus.bap.paymentprocess.application.port.out.DuplicatePrompts;
import com.horus.bap.paymentprocess.application.port.out.ProcessMessageCorrelator;
import com.horus.bap.paymentprocess.application.service.DuplicateStepsService;
import com.horus.bap.commons.web.ServiceTokenProvider;
import io.github.dhluong90.bpm.process.spi.ServiceAdapter;
import io.github.dhluong90.bpm.process.spi.ServiceTaskHandler;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.client.RestClient;

/** The repeat-payment warning (#303): the lookup in payments, the open question, the answer and the five process steps. */
@Configuration
@EnableConfigurationProperties(DuplicateProperties.class)
class DuplicateConfig {

    @Bean
    DuplicateLookup duplicateLookup(DownstreamProperties props, ServiceTokenProvider tokens) {
        return new RestDuplicateLookup(RestClient.builder(), props, tokens);
    }

    @Bean
    DuplicatePrompts duplicatePrompts(JdbcClient jdbc, Clock clock, DuplicateProperties p) {
        return new JdbcDuplicatePrompts(jdbc, clock, p.promptRetention());
    }

    @Bean
    DuplicateStepsService duplicateStepsService(DuplicateLookup lookup, DuplicatePrompts prompts, CaseStore cases,
                                                ProcessMessageCorrelator correlator, DuplicateProperties p, Clock clock) {
        return new DuplicateStepsService(lookup, prompts, cases, correlator, p, clock);
    }

    @Bean
    ServiceAdapter findDuplicateStep(DuplicateSteps steps) {
        return DuplicateProcessSteps.find(steps);
    }

    @Bean
    ServiceTaskHandler duplicatePromptStep(DuplicateSteps steps) {
        return DuplicateProcessSteps.open(steps);
    }

    @Bean
    ServiceTaskHandler duplicateCloseStep(DuplicateSteps steps) {
        return DuplicateProcessSteps.close(steps);
    }

    @Bean
    ServiceTaskHandler duplicateDueStep(DuplicateSteps steps) {
        return DuplicateProcessSteps.due(steps);
    }
}
