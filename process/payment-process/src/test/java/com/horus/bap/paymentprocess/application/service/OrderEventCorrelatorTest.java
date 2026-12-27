package com.horus.bap.paymentprocess.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.horus.bap.paymentprocess.application.port.out.ProcessMessageCorrelator;
import com.horus.bap.paymentprocess.application.port.out.ProcessMessageCorrelator.CorrelationOutcome;
import com.horus.bap.paymentprocess.application.service.OrderEventCorrelator.Result;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Verifies retry, backoff, late-catch correlation, and drop logging in {@link OrderEventCorrelator} (W98). */
class OrderEventCorrelatorTest {

    private final ObjectMapper json = JsonMapper.builder().build();

    private static String eventJson(String type, String id, String tenantId, String uetr, String reasonCode) {
        String reason = reasonCode == null ? "" : ",\"reasonCode\":\"" + reasonCode + "\",\"reasonMessage\":\"Declined\"";
        return """
                {"specversion":"1.0","id":"%s","source":"/horus/dbk/payments","type":"%s","subject":"pmt_1",
                "time":"2026-11-29T10:00:00Z","tenantid":"%s","uetr":"%s",
                "data":{"paymentId":"pmt_1","uetr":"%s","status":"%s"%s}}
                """.formatted(
                id, type, tenantId, uetr, uetr,
                OrderEventCorrelator.ACCEPTED_EVENT_TYPE.equals(type) ? "ACCEPTED" : "REJECTED",
                reason);
    }

    @Test
    void defaultBackoffBudgetIsThreeRetriesTotallingFiveSeconds() {
        assertThat(OrderEventCorrelator.DEFAULT_RETRY_BACKOFFS).hasSize(3);
        Duration total = OrderEventCorrelator.DEFAULT_RETRY_BACKOFFS.stream().reduce(Duration.ZERO, Duration::plus);
        assertThat(total).isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    void correlatesAcceptedEventImmediatelyOnUetr() {
        List<String> calls = new ArrayList<>();
        ProcessMessageCorrelator port = (tenantId, messageName, key, vars, idem) -> {
            calls.add(tenantId + "|" + messageName + "|" + key + "|" + vars.get("status") + "|" + idem);
            return CorrelationOutcome.DELIVERED;
        };
        List<Duration> sleeps = new ArrayList<>();
        OrderEventCorrelator correlator = new OrderEventCorrelator(
                port, json, OrderEventCorrelator.DEFAULT_RETRY_BACKOFFS, sleeps::add);

        Result result = correlator.handleMessage(eventJson(
                OrderEventCorrelator.ACCEPTED_EVENT_TYPE, "evt_1", "bank-a", "uetr-100", null));

        assertThat(result).isEqualTo(Result.CORRELATED);
        assertThat(calls).containsExactly("bank-a|payments.order.accepted.v1|uetr-100|ACCEPTED|evt_1");
        assertThat(sleeps).isEmpty();
    }

    @Test
    void correlatesTheV2FailedEventOnThePaymentIdWithTheIsoReasonFirst() {
        List<String> calls = new ArrayList<>();
        ProcessMessageCorrelator port = (tenantId, messageName, key, vars, idem) -> {
            calls.add(tenantId + "|" + messageName + "|" + key + "|" + vars.get("status") + "|" + vars.get("reasonCode") + "|" + idem);
            return CorrelationOutcome.DELIVERED;
        };
        OrderEventCorrelator correlator = new OrderEventCorrelator(
                port, json, OrderEventCorrelator.DEFAULT_RETRY_BACKOFFS, d -> { });

        Result result = correlator.handleMessage("""
                {"specversion":"1.0","id":"evt_9","source":"/horus/dbk/payments","type":"%s","subject":"pmt_9",
                "time":"2026-12-09T10:00:00Z","tenantid":"bank-a",
                "data":{"paymentId":"pmt_9","status":"FAILED","reasonCode":"HUB_REJECTED","isoReasonCode":"AC04"}}
                """.formatted(OrderEventCorrelator.FAILED_V2_EVENT_TYPE));

        assertThat(result).isEqualTo(Result.CORRELATED);
        assertThat(calls).containsExactly("bank-a|payments.order.failed.v2|pmt_9|FAILED|AC04|evt_9");
    }

    @Test
    void theV2FailedEventKeepsTheCanonicalNameMismatchNotTheIsoCode() {
        List<String> calls = new ArrayList<>();
        ProcessMessageCorrelator port = (tenantId, messageName, key, vars, idem) -> {
            calls.add(vars.get("status") + "|" + vars.get("reasonCode") + "|" + vars.get("isoReasonCode"));
            return CorrelationOutcome.DELIVERED;
        };
        OrderEventCorrelator correlator = new OrderEventCorrelator(
                port, json, OrderEventCorrelator.DEFAULT_RETRY_BACKOFFS, d -> { });

        correlator.handleMessage("""
                {"specversion":"1.0","id":"evt_10","source":"/horus/dbk/payments","type":"%s","subject":"pmt_10",
                "time":"2026-12-09T10:00:00Z","tenantid":"bank-a",
                "data":{"paymentId":"pmt_10","status":"FAILED","reasonCode":"NAME_MISMATCH","isoReasonCode":"BE01"}}
                """.formatted(OrderEventCorrelator.FAILED_V2_EVENT_TYPE));

        assertThat(calls).containsExactly("FAILED|NAME_MISMATCH|BE01");
    }

    private static String heldOrderEvent(String type, String data) {
        return "{\"specversion\":\"1.0\",\"id\":\"evt_h\",\"type\":\"" + type + "\",\"tenantid\":\"bank-a\",\"data\":" + data + "}";
    }

    /** #674: both ends of a hold wake the payment by its id, and nothing else of the event is passed on. */
    @Test
    void theEndOfAHoldWakesThePaymentByItsId() {
        for (String type : List.of(OrderEventCorrelator.SCREENED_V2_EVENT_TYPE, OrderEventCorrelator.BLOCKED_V2_EVENT_TYPE)) {
            List<String> calls = new ArrayList<>();
            OrderEventCorrelator correlator = new OrderEventCorrelator((tenantId, messageName, key, vars, idem) -> {
                calls.add(tenantId + "|" + messageName + "|" + key + "|" + vars + "|" + idem);
                return CorrelationOutcome.DELIVERED;
            }, json, OrderEventCorrelator.DEFAULT_RETRY_BACKOFFS, d -> { });

            assertThat(correlator.handleMessage(heldOrderEvent(type, "{\"paymentId\":\"pmt_h\",\"reasonCode\":\"PAYMENT_BLOCKED\"}")))
                    .isEqualTo(Result.CORRELATED);
            assertThat(calls).containsExactly("bank-a|" + type + "|pmt_h|{paymentId=pmt_h}|evt_h");
        }
    }

    /** #674: an order blocked without a hold has no waiting payment. The consumer is not held up by retries for it. */
    @Test
    void anEndOfAHoldNobodyWaitsForIsIgnoredAtOnce() {
        AtomicInteger attempts = new AtomicInteger();
        List<Duration> sleeps = new ArrayList<>();
        OrderEventCorrelator correlator = new OrderEventCorrelator((tenantId, messageName, key, vars, idem) -> {
            attempts.incrementAndGet();
            return CorrelationOutcome.NOT_CORRELATED;
        }, json, OrderEventCorrelator.DEFAULT_RETRY_BACKOFFS, sleeps::add);

        assertThat(correlator.handleMessage(heldOrderEvent(OrderEventCorrelator.BLOCKED_V2_EVENT_TYPE, "{\"paymentId\":\"pmt_h\"}")))
                .isEqualTo(Result.IGNORED);
        assertThat(attempts).hasValue(1);
        assertThat(sleeps).isEmpty();
        assertThat(correlator.handleMessage(heldOrderEvent(OrderEventCorrelator.BLOCKED_V2_EVENT_TYPE, "{}"))).isEqualTo(Result.DROPPED);
    }

    @Test
    void retriesOnNotCorrelatedAndCorrelatesOnceCatchIsArmed() {
        AtomicInteger attempts = new AtomicInteger();
        List<Map<String, Object>> deliveredVars = new ArrayList<>();
        ProcessMessageCorrelator port = (tenantId, messageName, key, vars, idem) -> {
            if (attempts.incrementAndGet() < 3) {
                return CorrelationOutcome.NOT_CORRELATED;
            }
            deliveredVars.add(vars);
            return CorrelationOutcome.DELIVERED;
        };
        List<Duration> sleeps = new ArrayList<>();
        OrderEventCorrelator correlator = new OrderEventCorrelator(
                port, json, OrderEventCorrelator.DEFAULT_RETRY_BACKOFFS, sleeps::add);

        Result result = correlator.handleMessage(eventJson(
                OrderEventCorrelator.REJECTED_EVENT_TYPE, "evt_2", "bank-a", "uetr-200", "AC01"));

        assertThat(result).isEqualTo(Result.CORRELATED);
        assertThat(attempts.get()).isEqualTo(3);
        assertThat(sleeps).containsExactly(Duration.ofMillis(500), Duration.ofMillis(1500));
        assertThat(deliveredVars).singleElement().satisfies(vars -> {
            assertThat(vars).containsEntry("status", "REJECTED");
            assertThat(vars).containsEntry("reasonCode", "AC01");
            assertThat(vars).containsEntry("uetr", "uetr-200");
        });
    }

    @Test
    void logsAndDropsAfterThreeExhaustedRetries() {
        Logger logger = (Logger) LoggerFactory.getLogger(OrderEventCorrelator.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            AtomicInteger attempts = new AtomicInteger();
            ProcessMessageCorrelator port = (tenantId, messageName, key, vars, idem) -> {
                attempts.incrementAndGet();
                return CorrelationOutcome.NOT_CORRELATED;
            };
            List<Duration> sleeps = new ArrayList<>();
            OrderEventCorrelator correlator = new OrderEventCorrelator(
                    port, json, OrderEventCorrelator.DEFAULT_RETRY_BACKOFFS, sleeps::add);

            Result result = correlator.handleMessage(eventJson(
                    OrderEventCorrelator.ACCEPTED_EVENT_TYPE, "evt_3", "bank-a", "uetr-300", null));

            assertThat(result).isEqualTo(Result.DROPPED);
            assertThat(attempts.get()).isEqualTo(4);
            assertThat(sleeps).containsExactlyElementsOf(OrderEventCorrelator.DEFAULT_RETRY_BACKOFFS);
            assertThat(appender.list)
                    .anySatisfy(log -> {
                        assertThat(log.getLevel()).isEqualTo(Level.WARN);
                        assertThat(log.getFormattedMessage()).contains("dropping", "evt_3", "uetr-300", "3 retries");
                    });
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void ignoresOtherOrderEventTypesWithoutCorrelating() {
        AtomicInteger attempts = new AtomicInteger();
        ProcessMessageCorrelator port = (tenantId, messageName, key, vars, idem) -> {
            attempts.incrementAndGet();
            return CorrelationOutcome.DELIVERED;
        };
        OrderEventCorrelator correlator = new OrderEventCorrelator(
                port, json, List.of(Duration.ofMillis(1)), d -> {});

        Result result = correlator.handleMessage(eventJson(
                "payments.order.created.v1", "evt_4", "bank-a", "uetr-400", null));

        assertThat(result).isEqualTo(Result.IGNORED);
        assertThat(attempts.get()).isZero();
    }
}
