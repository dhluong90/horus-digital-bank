package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.RecallUseCase;
import com.horus.bap.payments.application.port.out.CustomerStepUp;
import com.horus.bap.payments.application.port.out.HubRecalls;
import com.horus.bap.payments.application.port.out.M4Events;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.application.port.out.RecallStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.config.M4Properties;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** S2 (accepted): the token is spent before the transaction; the loser of the cap race gets the cap error, nothing is inserted, the token is consumed once. */
class RecallCapRaceTest {

    static final String T = "bank-a";
    static final Instant NOW = Instant.parse("2026-12-16T03:00:00Z");

    @Test
    void losingTheCapRaceBurnsTheTokenOnceAndInsertsNothing() {
        RecallStore store = mock(RecallStore.class);
        OrderV2Store orders = mock(OrderV2Store.class);
        CustomerStepUp stepUp = mock(CustomerStepUp.class);
        StepUpRule rule = mock(StepUpRule.class);
        PaymentOrderV2 order = mock(PaymentOrderV2.class);
        when(order.partyId()).thenReturn("C-1001");
        when(order.paymentType()).thenReturn("SG_FAST_ACCOUNT");
        when(order.creditorKind()).thenReturn("ACCOUNT");
        when(order.status()).thenReturn(com.horus.bap.payments.domain.model.v2.OrderStateV2.SETTLED);
        when(order.settledAt()).thenReturn(NOW.minusSeconds(3600));
        when(order.amount()).thenReturn(Money.ofMinor("SGD", 500_000));
        when(orders.find(T, "pmt_1")).thenReturn(Optional.of(order));
        when(store.find(anyString(), anyString())).thenReturn(Optional.empty());
        when(store.latestForPayment(T, "pmt_1")).thenReturn(Optional.empty());
        when(store.countOpened(anyString(), anyString(), any(), any())).thenReturn(2); // one place left when read without the lock
        when(store.lockAndCountOpened(anyString(), anyString(), any(), any())).thenReturn(3); // a parallel request took it
        when(rule.required(anyString(), anyString(), any(), any(), any())).thenReturn(true);
        java.util.concurrent.atomic.AtomicBoolean inTx = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicBoolean consumedInsideTx = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicInteger burned = new java.util.concurrent.atomic.AtomicInteger();
        when(stepUp.consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap())).thenAnswer(inv -> {
            consumedInsideTx.set(inTx.get());
            return new CustomerStepUp.Consumed("auth-1", "TOTP", NOW);
        });
        Transactions tx = new Transactions() {
            @Override
            public <R> R inTransaction(java.util.function.Supplier<R> work) {
                inTx.set(true);
                try {
                    return work.get();
                } finally {
                    inTx.set(false);
                }
            }
        };
        M4Properties.Recall props = new M4Properties.Recall(30, null, null, 105, true, "linked_customer_id", "NONE", 3, "RECALL_REQUEST", null, null);
        M4Properties.RecallSend retry = new M4Properties.RecallSend(true, Duration.ofSeconds(30), Duration.ofSeconds(30), 50,
                Duration.ofSeconds(15), Duration.ofHours(24), Duration.ofMinutes(1), Duration.ofMinutes(30));
        var service = new RecallService(store, orders, new MaskedPayees(orders), mock(HubRecalls.class), mock(M4Events.class), tx,
                Clock.fixed(NOW, ZoneOffset.UTC), props, retry, mock(AlertService.class), rule, stepUp, ZoneOffset.UTC, burned::incrementAndGet);

        assertThatThrownBy(() -> service.request(new RecallUseCase.Request(T, "C-1001", "pmt_1", "MISTAKE", null, "k1", "c1", "tok", "dev-1")))
                .isInstanceOfSatisfying(ProblemException.class, e -> {
                    assertThat(e.code()).isEqualTo("RECALL_DAILY_LIMIT_REACHED");
                    assertThat(e.getMessage()).contains("confirm again");
                });
        verify(stepUp, times(1)).consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap());
        assertThat(consumedInsideTx).as("no iam call inside the transaction").isFalse();
        assertThat(burned).hasValue(1);
        verify(store, never()).insert(any());
    }
}
