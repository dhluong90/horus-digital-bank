package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.RecallUseCase;
import com.horus.bap.payments.application.port.out.CustomerStepUp;
import com.horus.bap.payments.application.port.out.HubRecalls;
import com.horus.bap.payments.application.port.out.M4Events;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.application.port.out.RecallStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.config.M4Properties;
import com.horus.bap.payments.domain.model.Recall;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * The {@code recalls} feature switch (TR-PAY-RCL-06, ADR-0013): off, a new request is 422 RECALL_NOT_ALLOWED; cases already open are
 * still decided, sent and drained. And the four-eyes identity rule of the service (An M1).
 */
class RecallSwitchTest {

    static final String T = "bank-a";
    static final Instant NOW = Instant.parse("2026-12-16T03:00:00Z");

    final RecallStore store = mock(RecallStore.class);
    final OrderV2Store orders = mock(OrderV2Store.class);
    final HubRecalls hub = mock(HubRecalls.class);
    final M4Events events = mock(M4Events.class);
    final Transactions tx = new Transactions() {
        @Override
        public <R> R inTransaction(java.util.function.Supplier<R> work) {
            return work.get();
        }
    };

    RecallService service(boolean enabled) {
        M4Properties.Recall props = new M4Properties.Recall(30, null, null, 105, enabled, "linked_customer_id", "NONE", 3, "RECALL_REQUEST", null, null);
        M4Properties.RecallSend retry = new M4Properties.RecallSend(true, Duration.ofSeconds(30), Duration.ofSeconds(30), 50,
                Duration.ofSeconds(15), Duration.ofHours(24), Duration.ofMinutes(1), Duration.ofMinutes(30));
        return new RecallService(store, orders, new MaskedPayees(orders), hub, events, tx, Clock.fixed(NOW, ZoneOffset.UTC), props, retry,
                mock(AlertService.class), mock(StepUpRule.class), mock(CustomerStepUp.class), ZoneOffset.UTC, () -> { });
    }

    static Recall recall(Recall.Status status) {
        return new Recall(T, "rcl_1", "pmt_1", "C-1001", "MISTAKE", "AC03", null, status, "C-1001", null, null, null, "RCL-1", null,
                NOW.minusSeconds(600), null, null, null);
    }

    @Test
    void recallsOffRefusesNewRequests() {
        when(store.find(anyString(), anyString())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service(false).request(new RecallUseCase.Request(T, "C-1001", "pmt_1", "MISTAKE", null, "k1", "c1")))
                .isInstanceOfSatisfying(ProblemException.class, e -> {
                    assertThat(e.status()).isEqualTo(422);
                    assertThat(e.code()).isEqualTo("RECALL_NOT_ALLOWED");
                });
        verify(store, never()).insert(any());
    }

    @Test
    void recallsOffStillDrainsOpenCases() {
        Recall approved = recall(Recall.Status.APPROVED);
        when(store.find(T, "rcl_1")).thenReturn(Optional.of(approved));
        when(store.findForUpdate(T, "rcl_1")).thenReturn(Optional.of(approved));
        PaymentOrderV2 order = mock(PaymentOrderV2.class);
        when(order.endToEndId()).thenReturn("E2E-1");
        when(orders.find(T, "pmt_1")).thenReturn(Optional.of(order));
        when(hub.request(anyString(), any())).thenReturn(new HubRecalls.Sent("HRC-1"));

        Recall sent = service(false).send(T, "rcl_1", "c1");

        assertThat(sent.status()).isEqualTo(Recall.Status.SENT);
        ArgumentCaptor<Recall> saved = ArgumentCaptor.forClass(Recall.class);
        verify(store).update(saved.capture());
        assertThat(saved.getValue().hubRecallId()).isEqualTo("HRC-1");
    }

    @Test
    void recallsOffStillLetsAnOperatorDecideAnOpenCase() {
        Recall open = recall(Recall.Status.REQUESTED);
        when(store.findForUpdate(T, "rcl_1")).thenReturn(Optional.of(open));
        Recall rejected = service(false).reject(T, "rcl_1", new RecallUseCase.Operator("op-mai", Set.of()), "already returned", "c1");
        assertThat(rejected.status()).isEqualTo(Recall.Status.REJECTED);
    }

    @Test
    void anOperatorLinkedToTheCustomerWhoAskedOrWithNoLinkInformationCannotDecide() {
        Recall open = recall(Recall.Status.REQUESTED);
        when(store.findForUpdate(T, "rcl_1")).thenReturn(Optional.of(open));
        RecallService service = service(true);
        assertThatThrownBy(() -> service.reject(T, "rcl_1", new RecallUseCase.Operator("staff-77", Set.of("C-1001")), "no", "c1"))
                .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.code()).isEqualTo("FOUR_EYES_REQUIRED"));
        assertThatThrownBy(() -> service.reject(T, "rcl_1", new RecallUseCase.Operator("staff-77", null), "no", "c1"))
                .isInstanceOfSatisfying(ProblemException.class, e -> {
                    assertThat(e.status()).isEqualTo(403);
                    assertThat(e.code()).isEqualTo("FOUR_EYES_IDENTITY_UNKNOWN");
                });
        assertThatThrownBy(() -> service.reject(T, "rcl_1", null, "no", "c1")).isInstanceOf(ProblemException.class);
        verify(store, never()).update(any());
    }

    @Test
    void theSendBackoffDoublesFromTheBaseAndStopsAtTheCap() {
        M4Properties.RecallSend retry = new M4Properties.RecallSend(true, Duration.ofSeconds(30), Duration.ofSeconds(30), 50,
                Duration.ofSeconds(15), Duration.ofHours(24), Duration.ofMinutes(1), Duration.ofMinutes(30));
        assertThat(retry.backoff(1)).isEqualTo(Duration.ofMinutes(1));
        assertThat(retry.backoff(2)).isEqualTo(Duration.ofMinutes(2));
        assertThat(retry.backoff(5)).isEqualTo(Duration.ofMinutes(16));
        assertThat(retry.backoff(6)).isEqualTo(Duration.ofMinutes(30));
        assertThat(retry.backoff(500)).isEqualTo(Duration.ofMinutes(30));
    }

    /** A list of any length is one read of the orders. */
    @Test
    void theListOfCasesReadsItsPaymentsInOneQuery() {
        var recalls = java.util.List.of(recall(Recall.Status.REQUESTED), recall(Recall.Status.REQUESTED));
        assertThat(service(true).paymentsOf(T, recalls)).isEmpty();
        verify(orders).findAll(T, java.util.List.of("pmt_1"));
        verify(orders, never()).find(any(), any());
    }
}
