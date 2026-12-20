package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.adapter.out.acl.RestHubRecalls;
import com.horus.bap.payments.application.port.in.RecallUseCase;
import com.horus.bap.payments.application.port.out.DeviceBindings;
import com.horus.bap.payments.application.port.out.HubRecalls;
import com.horus.bap.payments.application.port.out.RecallStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.config.M4Properties;
import com.horus.bap.payments.domain.model.Recall;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.web.client.RestClient;

/**
 * The recall controls that need no database: the config defaults, the step-up rule with the new-device cooling-off, and the hub
 * sweeper's behaviour when the hub does not answer (ADR-0013). Banking examples: Tan Wei Ming (C-1001) pays SGD 2,500.00.
 */
class RecallHardeningTest {

    static final Instant NOW = Instant.parse("2026-12-20T02:00:00Z");
    static final String T = "bank-a";

    // ---- configuration ------------------------------------------------------------------------------------------------

    @Test
    void theDefaultsAreThreeRecallsADayThePaymentStepUpActionAndAMaxAgeOfOneDay() {
        Binder binder = new Binder(new MapConfigurationPropertySource(Map.of()));
        M4Properties.Recall recall = binder.bindOrCreate("payments.recall", M4Properties.Recall.class);
        assertThat(recall.maxPerDay()).isEqualTo(3);
        assertThat(recall.stepUpAction()).isEqualTo("RECALL_REQUEST");
        assertThat(recall.reasonLabels()).containsKeys("MISTAKE", "WRONG_AMOUNT", "OTHER");
        assertThat(binder.bindOrCreate("payments.recall.send-retry", M4Properties.RecallSend.class).maxAge()).isEqualTo(Duration.ofHours(24));
        assertThat(binder.bindOrCreate("payments.step-up-rule", M4Properties.StepUpRule.class).coolingOffEnabled()).isFalse();
    }

    @Test
    void theHubCallMustBeShorterThanTheLeaseOrTheServiceDoesNotStart() {
        M4Properties.RecallSend retry = new M4Properties.RecallSend(true, Duration.ofSeconds(30), Duration.ofSeconds(30), 50,
                Duration.ofSeconds(15), Duration.ofHours(24), Duration.ofMinutes(1), Duration.ofMinutes(30));
        retry.requireLeaseAboveHubCall(Duration.ofSeconds(5), Duration.ofSeconds(25)); // 30 seconds inside a 30 minute lease: fine
        assertThatThrownBy(() -> retry.requireLeaseAboveHubCall(Duration.ofMinutes(10), Duration.ofMinutes(20)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("backoff-max");
    }

    // ---- step-up rule ---------------------------------------------------------------------------------------------------

    private StepUpRule rule(boolean coolingOff, DeviceBindings devices) {
        OrderV2Policy policy = new OrderV2Policy(Map.of(), Set.of(), Map.of(), Duration.ofHours(1), Duration.ZERO, false, Duration.ZERO,
                Duration.ZERO, Map.of("SG_FAST_ACCOUNT", Money.ofMinor("SGD", 100_000)));
        return new StepUpRule(policy, devices, Clock.fixed(NOW, ZoneOffset.UTC), new M4Properties.StepUpRule(coolingOff, 12, "X"));
    }

    @Test
    void aPaymentFromTheTypeFloorNeedsStepUpAndOneBelowDoesNot() {
        StepUpRule rule = rule(false, mock(DeviceBindings.class));
        assertThat(rule.required(T, "C-1001", "SG_FAST_ACCOUNT", Money.ofMinor("SGD", 250_000), null)).isTrue();
        assertThat(rule.required(T, "C-1001", "SG_FAST_ACCOUNT", Money.ofMinor("SGD", 99_999), null)).isFalse();
        assertThat(rule.required(T, "C-1001", "OWN_TRANSFER", Money.ofMinor("SGD", 9_900_000), null)).isFalse(); // a type with no floor
    }

    @Test
    void aDeviceBoundLessThanTwelveHoursAgoOneWeNeverHeardOfOrNoDeviceAtAllIsStillInTheCoolingOff() {
        DeviceBindings devices = mock(DeviceBindings.class);
        when(devices.activatedAt(T, "C-1001", "dev-new")).thenReturn(Optional.of(NOW.minus(Duration.ofHours(2))));
        when(devices.activatedAt(T, "C-1001", "dev-old")).thenReturn(Optional.of(NOW.minus(Duration.ofHours(13))));
        when(devices.activatedAt(T, "C-1001", "dev-unknown")).thenReturn(Optional.empty());
        when(devices.activatedAt(T, "C-1001", "dev-down")).thenThrow(new DeviceBindings.Unavailable("iam down", null));
        StepUpRule rule = rule(true, devices);
        Money small = Money.ofMinor("SGD", 5_000);
        assertThat(rule.required(T, "C-1001", "SG_FAST_ACCOUNT", small, "dev-new")).isTrue();
        assertThat(rule.required(T, "C-1001", "SG_FAST_ACCOUNT", small, "dev-old")).isFalse();
        assertThat(rule.required(T, "C-1001", "SG_FAST_ACCOUNT", small, "dev-unknown")).isTrue();
        assertThat(rule.required(T, "C-1001", "SG_FAST_ACCOUNT", small, "dev-down")).isTrue();
        assertThat(rule.required(T, "C-1001", "SG_FAST_ACCOUNT", small, null)).isTrue();
        // With the cooling-off off, a small payment on a new device needs nothing.
        assertThat(rule(false, devices).required(T, "C-1001", "SG_FAST_ACCOUNT", small, "dev-new")).isFalse();
    }

    // ---- the sweeper and the hub ---------------------------------------------------------------------------------------

    private static final Transactions TX = new Transactions() {
        @Override
        public <R> R inTransaction(java.util.function.Supplier<R> work) {
            return work.get();
        }
    };

    private static Recall approved(String id) {
        return new Recall(T, id, "pmt_1", "C-1001", "MISTAKE", "AC03", null, Recall.Status.APPROVED, "C-1001", "op-mai", null, null, "RCL-1", null,
                NOW.minusSeconds(600), NOW.minusSeconds(300), null, null);
    }

    private RecallSendSweeper sweeper(RecallStore store, RecallUseCase recalls) {
        M4Properties.RecallSend retry = new M4Properties.RecallSend(true, Duration.ofSeconds(30), Duration.ofSeconds(30), 50,
                Duration.ofSeconds(15), Duration.ofHours(24), Duration.ofMinutes(1), Duration.ofMinutes(30));
        return new RecallSendSweeper(store, recalls, TX, Clock.fixed(NOW, ZoneOffset.UTC), retry);
    }

    @Test
    void oneHubThatDoesNotAnswerEndsTheBatchAndTheCasesNotCalledGetTheirLeaseBack() {
        RecallStore store = mock(RecallStore.class);
        RecallUseCase recalls = mock(RecallUseCase.class);
        List<RecallStore.Due> due = List.of(new RecallStore.Due(T, "rcl_1"), new RecallStore.Due(T, "rcl_2"), new RecallStore.Due(T, "rcl_3"));
        when(store.claimDueSends(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt())).thenReturn(due);
        when(recalls.trySend(anyString(), anyString(), anyString())).thenReturn(new RecallUseCase.SendResult(approved("rcl_1"), true));

        assertThat(sweeper(store, recalls).sweep()).isZero();

        verify(recalls, times(1)).trySend(anyString(), anyString(), anyString());
        verify(store).releaseLeases(org.mockito.ArgumentMatchers.eq(due.subList(1, 3)), any());
    }

    @Test
    void aHubFailureThatCarriesTheHubsBodyIsNeverWrittenToTheLog() {
        RecallStore store = mock(RecallStore.class);
        RecallUseCase recalls = mock(RecallUseCase.class);
        when(store.claimDueSends(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(List.of(new RecallStore.Due(T, "rcl_1"), new RecallStore.Due(T, "rcl_2")));
        when(recalls.trySend(T, "rcl_1", "recall-send-sweep")).thenThrow(new IllegalStateException("502 body {\"account\":\"0123456789\",\"name\":\"Tan Mei Ling\"}"));
        when(recalls.trySend(T, "rcl_2", "recall-send-sweep")).thenReturn(new RecallUseCase.SendResult(approved("rcl_2"), false));

        Logger logger = (Logger) LoggerFactory.getLogger(RecallSendSweeper.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            sweeper(store, recalls).sweep();
        } finally {
            logger.detachAppender(appender);
        }
        assertThat(appender.list).isNotEmpty();
        assertThat(appender.list).allSatisfy(e -> {
            assertThat(e.getFormattedMessage()).doesNotContain("0123456789").doesNotContain("Tan Mei Ling").doesNotContain("body");
            assertThat(e.getThrowableProxy()).isNull();
        });
        verify(recalls).trySend(T, "rcl_2", "recall-send-sweep"); // the next case was still tried: a failure is not a hub that is silent
        verify(store, never()).releaseLeases(any(), any());
    }

    private static RestHubRecalls hub(String baseUrl) {
        return new RestHubRecalls(RestClient.builder(), baseUrl, Duration.ofMillis(300), Duration.ofMillis(300),
                new ServiceTokenProvider("", "", "", RestClient.builder(), Clock.systemUTC()));
    }

    private static final HubRecalls.Request ASK = new HubRecalls.Request("E2E1", "rcl_1", "AC03", "RCL-1", null);

    @Test
    void aHubThatCannotBeReachedIsNoAnswerAndOneThatSendsUnreadableTextLeaksNoneOfIt() throws Exception {
        assertThat(hub("http://127.0.0.1:1").request(T, ASK)).isInstanceOf(HubRecalls.NoAnswer.class);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = "{\"recallId\": SECRET-IBAN-0123456789".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            HubRecalls.Outcome outcome = hub("http://127.0.0.1:" + server.getAddress().getPort()).request(T, ASK);
            assertThat(outcome).isInstanceOf(HubRecalls.Unavailable.class);
            assertThat(((HubRecalls.Unavailable) outcome).detail()).doesNotContain("SECRET").doesNotContain("0123456789");
        } finally {
            server.stop(0);
        }
    }
}
