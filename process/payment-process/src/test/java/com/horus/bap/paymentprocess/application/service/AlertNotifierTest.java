package com.horus.bap.paymentprocess.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.out.AlertNotices;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway;
import com.horus.bap.paymentprocess.application.service.AlertNotifier.Result;
import com.horus.bap.paymentprocess.application.service.AlertNotifier.Route;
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
            if (sendFails) {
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
            "CREDIT_RECEIVED", new Route(false, "PUSH", null));

    AlertNotifier notifier() {
        return new AlertNotifier(customers, notices, JsonMapper.builder().build(), routes);
    }

    static String event(String id, String tenant, String kind, String title, String body) {
        return "{\"specversion\":\"1.0\",\"id\":\"" + id + "\",\"type\":\"payments.alert.raised.v1\",\"tenantid\":\"" + tenant + "\","
                + "\"data\":{\"alertId\":\"al_" + id + "\",\"partyId\":\"C-1001\",\"kind\":\"" + kind + "\",\"title\":\"" + title + "\","
                + "\"body\":\"" + body + "\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":12000},"
                + "\"counterpartyNameMasked\":\"SP S*****\",\"createdAt\":\"2026-12-01T01:00:00Z\"}}";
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
    void aFailedSendIsNotMarkedSoTheRedeliveryTellsTheCustomer() {
        String e = event("e4", "bank-a", "RECALL_REQUESTED", "Recall requested", "S$120.00");
        sendFails = true;
        assertThatThrownBy(() -> notifier().handleMessage(e)).isInstanceOf(IllegalStateException.class);
        assertThat(told).isEmpty();

        sendFails = false;
        assertThat(notifier().handleMessage(e)).isEqualTo(Result.SENT);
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
    void otherEventsAndBrokenOnesAreIgnored() {
        assertThat(notifier().handleMessage(null)).isEqualTo(Result.IGNORED);
        assertThat(notifier().handleMessage("not json {")).isEqualTo(Result.IGNORED);
        assertThat(notifier().handleMessage("{\"id\":\"x\",\"type\":\"payments.recall.changed.v1\",\"tenantid\":\"bank-a\",\"data\":{}}"))
                .isEqualTo(Result.IGNORED);
        String noTenant = "{\"id\":\"e8\",\"type\":\"payments.alert.raised.v1\",\"data\":{\"alertId\":\"a\",\"partyId\":\"C-1\","
                + "\"kind\":\"MANDATE_DEBIT\",\"body\":\"b\"}}";
        assertThat(notifier().handleMessage(noTenant)).isEqualTo(Result.IGNORED);
        assertThat(sent).isEmpty();
    }
}
