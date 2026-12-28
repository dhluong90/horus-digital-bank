package com.horus.bap.paymentprocess.config;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.adapter.in.process.ReviewProcessSteps;
import com.horus.bap.paymentprocess.adapter.out.http.DownstreamProperties;
import com.horus.bap.paymentprocess.adapter.out.http.RestPaymentStops;
import com.horus.bap.paymentprocess.adapter.out.process.OverseasLimitProperties;
import com.horus.bap.paymentprocess.application.port.in.ReviewSteps;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway;
import com.horus.bap.paymentprocess.application.port.out.PaymentStops;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway;
import com.horus.bap.paymentprocess.application.service.NameCheckValidity;
import com.horus.bap.paymentprocess.application.service.ReviewStepsService;
import io.github.dhluong90.bpm.process.spi.ServiceAdapter;
import io.github.dhluong90.bpm.process.spi.ServiceTaskHandler;
import java.time.Clock;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/** Wires the wait of a payment held for a check and what follows the decision (#674). */
@Configuration
class ReviewConfig {

    @Bean
    PaymentStops paymentStops(DownstreamProperties props, ServiceTokenProvider tokens) {
        return new RestPaymentStops(RestClient.builder(), props, tokens);
    }

    @Bean
    NameCheckValidity nameCheckValidity(PaymentsGateway payments) {
        return new NameCheckValidity(payments);
    }

    @Bean
    ReviewSteps reviewSteps(OrdersV2Gateway orders, PaymentStops stops, NameCheckValidity nameCheck, Clock clock,
                            StepUpWaitProperties stepUp) {
        return new ReviewStepsService(orders, stops, nameCheck, clock, stepUp.sendMargin());
    }

    @Bean
    ServiceAdapter readReviewStep(ReviewSteps steps) {
        return ReviewProcessSteps.look(steps);
    }

    @Bean
    ServiceAdapter endUndecidedStep(ReviewSteps steps) {
        return ReviewProcessSteps.expire(steps);
    }

    @Bean
    ServiceAdapter checkStopsStep(ReviewSteps steps) {
        return ReviewProcessSteps.stops(steps);
    }

    @Bean
    ServiceAdapter checkBeforeSendingStep(ReviewSteps steps, OverseasLimitProperties overseas) {
        return ReviewProcessSteps.beforeSending(steps, tenant -> {
            OverseasLimitProperties.Totals totals = overseas.forTenant(tenant);
            return Map.of("xbPaynowDailyLimit", totals.paynowCrossBorder(), "swiftOutDailyLimit", totals.swiftOut());
        });
    }

    @Bean
    ServiceTaskHandler lastCheckStoppedStep() {
        return ReviewProcessSteps.lastCheckStopped();
    }

    @Bean
    ServiceTaskHandler withinRuleLimitsStep() {
        return ReviewProcessSteps.withinRuleLimits();
    }
}
