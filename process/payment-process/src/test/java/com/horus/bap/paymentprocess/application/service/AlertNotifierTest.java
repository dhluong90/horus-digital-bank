package com.horus.bap.paymentprocess.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.out.AlertDeadLetters;
import com.horus.bap.paymentprocess.application.port.out.AlertNotices;
import com.horus.bap.paymentprocess.application.port.out.DownstreamRejectedException;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway;
import com.horus.bap.paymentprocess.application.service.AlertNotifier.Result;
import com.horus.bap.paymentprocess.application.service.AlertNotifier.Route;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.json.JsonMapper;

/**
 * #313, #314: Satish's S$120.00 direct debit to SP Services is taken, his recall is requested, his repair is resolved, his mandate is ended.
 * Each is told to him once on the channel and template the bank configured for that kind, whatever number of times Kafka delivers the event.
 */
class AlertNotifierTest {

    record Sent(String tenant, String key, CustomerGateway.AlertCommand command) {
    }

    final List<Sent> sent = new ArrayList<>();
    final Set<String> told = new HashSet<>();
    boolean sendFails;
    int failuresLeft;
    boolean rejects;
    final List<String> parked = new ArrayList<>();
    final List<Duration> slept = new ArrayList<>();
    int retries;

    final AlertDeadLetters deadLetters = new AlertDeadLetters() {
        @Override
        public void park(String tenantId, String eventId, String kind, String reason) {
            parked.add(tenantId + "/" + eventId + "/" + reason);
        }

        @Override
        public void retried() {
            retries++;
        }
    };

    final CustomerGateway customers = new CustomerGateway() {
        @Override
        public Optional<PartyFacts> partyFacts(String tenantId, String partyId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public AccountRelationship accountRelationship(String tenantId, String partyId, String accountId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public SentAlert sendAlert(String tenantId, String key, AlertCommand command) {
            if (rejects) {
                throw new DownstreamRejectedException("400", null);
            }
            if (sendFails || failuresLeft-- > 0) {
                throw new IllegalStateException("customer down");
            }
            sent.add(new Sent(tenantId, key, command));
            return new SentAlert("A-1", "SENT");
        }

        @Override
        public Optional<PayeeFacts> payeeFacts(String tenantId, String partyId, String payeeId) {
            throw new UnsupportedOperationException();
        }
    };

    final AlertNotices notices = new AlertNotices() {
        @Override
        public boolean told(String tenantId, String eventId) {
            return told.contains(tenantId + "/" + eventId);
        }

        @Override
        public void markTold(String tenantId, String eventId, String alertId, String kind) {
            told.add(tenantId + "/" + eventId);
        }
    };

    Map<String, Route> routes = Map.of(
            "RECALL_REQUESTED", new Route(true, "PUSH_AND_EMAIL", "PAYMENT_RECALL_REQUESTED"),
            "REPAIR_RESOLVED", new Route(true, "PUSH", "PAYMENT_REPAIR_RESOLVED"),
            "MANDATE_DEBIT", new Route(true, "PUSH", "MANDATE_DEBIT"),
            "MANDATE_ENDED", new Route(true, "PUSH_AND_EMAIL", null),
            "PLAN_PAYMENT_FAILED", new Route(false, "PUSH", null),
            "CREDIT_RECEIVED", new Route(false, "PUSH", null));

    AlertNotifier notifier() {
        return new AlertNotifier(customers, notices, JsonMapper.builder().build(), routes, deadLetters,
                List.of(Duration.ofMillis(500), Duration.ofSeconds(2)), slept::add);
    }

    static String event(String id, String tenant, String kind, String title, String body) {
        return "{\"specversion\":\"1.0\",\"id\":\"" + id + "\",\"type\":\"payments.alert.raised.v1\",\"tenantid\":\"" + tenant + "\","
                + "\"data\":{\"alertId\":\"al_" + id + "\",\"partyId\":\"C-1001\",\"kind\":\"" + kind + "\",\"title\":\"" + title + "\","
                + "\"body\":\"" + body + "\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":12000},"
                + "\"counterpartyNameMasked\":\"SP S*****\",\"createdAt\":\"2026-12-01T01:00:00Z\"}}";
    }

    @Test
    void aTopicIsUsedInsteadOfTheKind() {
        routes = Map.of("PAYMENT_RETURNED", new Route(false, "PUSH", null), "LIMIT_RAISED", new Route(true, "PUSH_AND_EMAIL", null),
                "PLAN_PAYMENT_FAILED", new Route(false, "PUSH", null));
        String returned = event("e1", "bank-a", "PAYMENT_RETURNED", "Your higher limit has started", "Your PayNow limit went up");
        String raised = returned.replace("\"title\"", "\"topic\":\"LIMIT_RAISED\",\"title\"");

        assertThat(notifier().handleMessage(raised)).isEqualTo(Result.SENT);
        assertThat(sent).singleElement().satisfies(s -> assertThat(s.command().template()).isEqualTo("LIMIT_RAISED"));
        assertThat(notifier().handleMessage(returned.replace("e1", "e2"))).isEqualTo(Result.NOT_ROUTED);
        assertThat(notifier().handleMessage(raised.replace("e1", "e3").replace("LIMIT_RAISED", "PLAN_PAYMENT_FAILED"))).isEqualTo(Result.NOT_ROUTED);
    }

    @ParameterizedTest
    @CsvSource({
            "RECALL_REQUESTED,PUSH_AND_EMAIL,PAYMENT_RECALL_REQUESTED",
            "REPAIR_RESOLVED,PUSH,PAYMENT_REPAIR_RESOLVED",
            "MANDATE_DEBIT,PUSH,MANDATE_DEBIT",
            "MANDATE_ENDED,PUSH_AND_EMAIL,MANDATE_ENDED"})
    void eachKindIsToldOnItsOwnChannelAndTemplate(String kind, String channel, String template) {
        var result = notifier().handleMessage(event("e1", "bank-a", kind, "Heads up", "S$120.00 to SP S*****"));

        assertThat(result).isEqualTo(Result.SENT);
        assertThat(sent).hasSize(1);
        var s = sent.get(0);
        assertThat(s.tenant()).isEqualTo("bank-a");
        assertThat(s.key()).isEqualTo("alert-al_e1");
        assertThat(s.command().partyId()).isEqualTo("C-1001");
        assertThat(s.command().channel()).isEqualTo(channel);
        assertThat(s.command().template()).isEqualTo(template);
        assertThat(s.command().event()).isEqualTo(kind);
        assertThat(s.command().message()).isEqualTo("Heads up: S$120.00 to SP S*****");
        assertThat(s.command().amount()).isEqualTo(Money.ofMinor("SGD", 12_000));
        assertThat(s.command().payeeNameMasked()).isEqualTo("SP S*****");
        assertThat(s.command().reference()).isEqualTo("al_e1");
    }

    @Test
    void theSameEventDeliveredTwiceSendsOnce() {
        String e = event("e2", "bank-a", "MANDATE_DEBIT", "Direct debit taken", "S$120.00 to SP S*****");

        assertThat(notifier().handleMessage(e)).isEqualTo(Result.SENT);
        assertThat(notifier().handleMessage(e)).isEqualTo(Result.DUPLICATE);
        assertThat(sent).hasSize(1);
    }

    @Test
    void theSameEventIdOfAnotherBankIsNotADuplicate() {
        notifier().handleMessage(event("e3", "bank-a", "MANDATE_DEBIT", "t", "b"));

        assertThat(notifier().handleMessage(event("e3", "bank-b", "MANDATE_DEBIT", "t", "b"))).isEqualTo(Result.SENT);
        assertThat(sent).extracting(Sent::tenant).containsExactly("bank-a", "bank-b");
    }

    @Test
    void anOutageIsRetriedWithBackoffAndThenTold() {
        failuresLeft = 2;

        var result = notifier().handleMessage(event("e4", "bank-a", "RECALL_REQUESTED", "Recall requested", "S$120.00"));

        assertThat(result).isEqualTo(Result.SENT);
        assertThat(slept).containsExactly(Duration.ofMillis(500), Duration.ofSeconds(2));
        assertThat(retries).isEqualTo(2);
        assertThat(sent).hasSize(1);
        assertThat(parked).isEmpty();
    }

    @Test
    void anOutageThatOutlastsTheRetriesIsParkedNotDroppedAndNotMarkedTold() {
        sendFails = true;

        var result = notifier().handleMessage(event("e4b", "bank-a", "RECALL_REQUESTED", "Recall requested", "S$120.00"));

        assertThat(result).isEqualTo(Result.PARKED);
        assertThat(parked).containsExactly("bank-a/e4b/RETRIES_EXHAUSTED");
        assertThat(told).isEmpty();
    }

    @Test
    void aRefusalIsPermanentSoItIsParkedAtOnceWithoutRetry() {
        rejects = true;

        assertThat(notifier().handleMessage(event("e4c", "bank-a", "MANDATE_DEBIT", "t", "b"))).isEqualTo(Result.PARKED);
        assertThat(parked).containsExactly("bank-a/e4c/REJECTED");
        assertThat(slept).isEmpty();
    }

    @Test
    void aBadCurrencyIsParkedNotDropped() {
        String e = event("e9", "bank-a", "MANDATE_DEBIT", "t", "b").replace("\"SGD\"", "\"XXQ\"");

        assertThat(notifier().handleMessage(e)).isEqualTo(Result.PARKED);
        assertThat(parked).containsExactly("bank-a/e9/BAD_CURRENCY");
        assertThat(sent).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"bank a", "bank/a", "bank-a'; DROP TABLE x;--"})
    void aTenantOffThePatternIsParkedUnderUnknown(String tenant) {
        assertThat(notifier().handleMessage(event("e10", tenant, "MANDATE_DEBIT", "t", "b"))).isEqualTo(Result.PARKED);
        assertThat(parked).containsExactly("unknown/e10/BAD_TENANT");
        assertThat(sent).isEmpty();
    }

    @Test
    void aTenantLongerThan64IsParked() {
        assertThat(notifier().handleMessage(event("e11", "t".repeat(65), "MANDATE_DEBIT", "t", "b"))).isEqualTo(Result.PARKED);
        assertThat(parked).containsExactly("unknown/e11/BAD_TENANT");
    }

    @Test
    void aMalformedEventIsParkedAndNothingOfItsTextReachesTheLog() {
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(AlertNotifier.class);
        var appender = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            String secret = "{\"id\":\"e12\", IBAN SG12-SECRET-4455 {";

            assertThat(notifier().handleMessage(secret)).isEqualTo(Result.PARKED);

            assertThat(parked).containsExactly("unknown/unknown/MALFORMED");
            assertThat(appender.list).noneMatch(l -> l.getFormattedMessage().contains("SECRET")
                    || (l.getThrowableProxy() != null && l.getThrowableProxy().getMessage().contains("SECRET")));
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void aKindSwitchedOffOrNotConfiguredIsNotSent() {
        assertThat(notifier().handleMessage(event("e5", "bank-a", "CREDIT_RECEIVED", "t", "b"))).isEqualTo(Result.NOT_ROUTED);
        assertThat(notifier().handleMessage(event("e6", "bank-a", "PAYMENT_RETURNED", "t", "b"))).isEqualTo(Result.NOT_ROUTED);
        assertThat(sent).isEmpty();
    }

    @Test
    void anAlertWithoutAmountIsSentWithoutOne() {
        String e = "{\"id\":\"e7\",\"type\":\"payments.alert.raised.v1\",\"tenantid\":\"bank-a\",\"data\":{\"alertId\":\"al_7\","
                + "\"partyId\":\"C-1001\",\"kind\":\"MANDATE_ENDED\",\"title\":\"\",\"body\":\"Your direct debit to SP S***** was ended.\"}}";

        assertThat(notifier().handleMessage(e)).isEqualTo(Result.SENT);
        assertThat(sent.get(0).command().amount()).isNull();
        assertThat(sent.get(0).command().message()).isEqualTo("Your direct debit to SP S***** was ended.");
    }

    @Test
    void otherEventsAreIgnoredAndBrokenOnesAreParked() {
        assertThat(notifier().handleMessage(null)).isEqualTo(Result.IGNORED);
        assertThat(notifier().handleMessage("{\"id\":\"x\",\"type\":\"payments.recall.changed.v1\",\"tenantid\":\"bank-a\",\"data\":{}}"))
                .isEqualTo(Result.IGNORED);
        String noTenant = "{\"id\":\"e8\",\"type\":\"payments.alert.raised.v1\",\"data\":{\"alertId\":\"a\",\"partyId\":\"C-1\","
                + "\"kind\":\"MANDATE_DEBIT\",\"body\":\"b\"}}";
        assertThat(notifier().handleMessage(noTenant)).isEqualTo(Result.PARKED);
        String noBody = "{\"id\":\"e13\",\"type\":\"payments.alert.raised.v1\",\"tenantid\":\"bank-a\",\"data\":{\"alertId\":\"a\","
                + "\"partyId\":\"C-1\",\"kind\":\"MANDATE_DEBIT\"}}";
        assertThat(notifier().handleMessage(noBody)).isEqualTo(Result.PARKED);
        assertThat(parked).containsExactly("unknown/e8/BAD_TENANT", "bank-a/e13/MISSING_FIELD");
        assertThat(sent).isEmpty();
    }
}
