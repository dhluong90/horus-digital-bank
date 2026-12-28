package com.horus.bap.payments.config;

import com.horus.bap.commons.web.Ulid;
import com.horus.bap.payments.adapter.in.scheduler.ScheduledOrderActivationJob;
import com.horus.bap.payments.adapter.in.scheduler.StandingInstructionJob;
import com.horus.bap.payments.adapter.out.persistence.JdbcStandingInstructionStore;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.port.in.StandingInstructionUseCase;
import com.horus.bap.payments.application.port.out.EventPublisher;
import com.horus.bap.payments.application.port.out.StandingInstructionStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.application.service.AlertService;
import com.horus.bap.payments.application.service.MaskedPayees;
import com.horus.bap.payments.application.service.PlanAlerts;
import com.horus.bap.payments.application.service.Scheduling;
import com.horus.bap.payments.application.service.StandingInstructionService;
import com.horus.bap.payments.domain.model.v2.BusinessCalendar;
import java.time.Clock;
import java.time.ZoneId;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import tools.jackson.databind.ObjectMapper;

/** Scheduled and recurring payments (#311, #312): the calendar, standing instructions and the two jobs. */
@Configuration
@EnableConfigurationProperties(SchedulingProperties.class)
class SchedulingConfig {

    @Bean
    StandingInstructionStore standingInstructionStore(JdbcClient jdbc, ObjectMapper json) {
        return new JdbcStandingInstructionStore(jdbc, json);
    }

    @Bean
    BusinessCalendar businessCalendar(SchedulingProperties p) {
        return new BusinessCalendar(p.weekend(), java.util.Set.copyOf(p.holidays()), p.calendarThrough());
    }

    @Bean
    Scheduling scheduling(PaymentsV2Properties v2, SchedulingProperties p, BusinessCalendar calendar, StandingInstructionStore store) {
        Map<String, String> modes = v2.paymentTypes().entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().schedule()));
        return new Scheduling(modes, calendar, p.maxDaysAhead(), p.catchUpDays(), store, () -> Ulid.prefixed("sti"));
    }

    @Bean
    PlanAlerts planAlerts(StandingInstructionStore store, AlertService alerts, MaskedPayees payees, BusinessCalendar calendar, Clock clock,
                          PaymentsProperties props) {
        return new PlanAlerts(store, alerts, payees, calendar, clock, ZoneId.of(props.businessZone()));
    }

    @Bean
    StandingInstructionUseCase standingInstructionUseCase(StandingInstructionStore store, OrderV2UseCase orders, EventPublisher events, Transactions tx,
                                                          BusinessCalendar calendar, Clock clock, PaymentsProperties props,
                                                          SchedulingProperties p,
                                                          com.horus.bap.payments.application.port.out.BillReferenceProtector references,
                                                          com.horus.bap.payments.application.port.out.CustomerStepUp stepUp,
                                                          M4Properties.StepUpRule rule, PlanAlerts alerts) {
        return new StandingInstructionService(store, orders, events, tx, calendar, clock, ZoneId.of(props.businessZone()), p.catchUpDays(),
                p.referenceRetention(), references, stepUp, rule.planAmountRaiseAction(), alerts);
    }

    @Configuration
    @EnableScheduling
    static class Jobs {

        @Bean
        @ConditionalOnProperty(prefix = "payments.scheduling.activation", name = "enabled", havingValue = "true", matchIfMissing = true)
        ScheduledOrderActivationJob scheduledOrderActivationJob(OrderV2UseCase orders, SchedulingProperties p) {
            return new ScheduledOrderActivationJob(orders, p.activation().batch());
        }

        @Bean
        @ConditionalOnProperty(prefix = "payments.scheduling.occurrences", name = "enabled", havingValue = "true", matchIfMissing = true)
        StandingInstructionJob standingInstructionJob(StandingInstructionUseCase instructions, SchedulingProperties p) {
            return new StandingInstructionJob(instructions, p.occurrences().batch());
        }
    }
}
