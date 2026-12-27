package com.horus.bap.paymentprocess.config;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.adapter.in.process.ScamProcessSteps;
import com.horus.bap.paymentprocess.adapter.out.http.DownstreamProperties;
import com.horus.bap.paymentprocess.adapter.out.http.RestCallBackHoldGateway;
import com.horus.bap.paymentprocess.adapter.out.http.RestFraudGateway;
import com.horus.bap.paymentprocess.adapter.out.persistence.JdbcCallBackHolds;
import com.horus.bap.paymentprocess.application.port.in.ScamSteps;
import com.horus.bap.paymentprocess.application.port.out.CallBackHoldGateway;
import com.horus.bap.paymentprocess.application.port.out.CallBackHolds;
import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway;
import com.horus.bap.paymentprocess.application.port.out.DeviceGateway;
import com.horus.bap.paymentprocess.application.port.out.FraudGateway;
import com.horus.bap.paymentprocess.application.service.ScamService;
import com.horus.bap.paymentprocess.domain.model.CallBackSchedule;
import io.github.dhluong90.bpm.process.spi.ServiceAdapter;
import java.time.Clock;
import java.time.ZoneId;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.client.RestClient;

/** Wires the scam stage and the call-back hold (#304). */
@Configuration
@EnableConfigurationProperties(ScamProperties.class)
class ScamConfig {

    @Bean
    FraudGateway fraudGateway(ScamProperties scam, DownstreamProperties props, ServiceTokenProvider tokens) {
        return new RestFraudGateway(RestClient.builder(), scam.fraudUrl(), props, tokens);
    }

    @Bean
    CallBackHoldGateway callBackHoldGateway(DownstreamProperties props, ServiceTokenProvider tokens) {
        return new RestCallBackHoldGateway(RestClient.builder(), props, tokens);
    }

    @Bean
    CallBackHolds callBackHolds(JdbcClient jdbc, Clock clock) {
        return new JdbcCallBackHolds(jdbc, clock);
    }

    @Bean
    ScamSteps scamSteps(DeviceGateway devices, FraudGateway fraud, CallBackHoldGateway holds, CallBackHolds view, CaseStore cases,
                        PaymentTypeProperties types, PaymentsGateway payments, Clock clock, ScamProperties scam) {
        var schedule = new CallBackSchedule(scam.callOpens(), scam.callCloses(), ZoneId.of(scam.callZone()));
        return new ScamService(devices, fraud, holds, view, cases, types.catalog(), payments, clock,
                new ScamService.Settings(scam.enabled(), scam.warnScore(), scam.holdScore(), scam.velocityWindowHours(),
                        scam.callBackHours(), scam.expiryHours(), schedule));
    }

    @Bean
    ServiceAdapter scamFactsStep(ScamSteps steps) {
        return ScamProcessSteps.facts(steps);
    }

    @Bean
    ServiceAdapter scamOpenHoldStep(ScamSteps steps) {
        return ScamProcessSteps.openHold(steps);
    }

    @Bean
    ServiceAdapter scamSettleHoldStep(ScamSteps steps) {
        return ScamProcessSteps.settleHold(steps);
    }
}
