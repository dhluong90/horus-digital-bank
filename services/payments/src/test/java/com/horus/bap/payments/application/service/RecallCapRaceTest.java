package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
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

/** S2: a customer who loses the daily-cap race keeps the step-up token; it is spent only after the locked cap check passes. */
class RecallCapRaceTest {

    static final String T = "bank-a";
    static final Instant NOW = Instant.parse("2026-12-16T03:00:00Z");

    @Test
    void losingTheCapRaceDoesNotSpendTheToken() {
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
        Transactions tx = new Transactions() {
            @Override
            public <R> R inTransaction(java.util.function.Supplier<R> work) {
                return work.get();
            }
        };
        M4Properties.Recall props = new M4Properties.Recall(30, null, null, 105, true, "linked_customer_id", "NONE", 3, "RECALL_REQUEST", null, null);
        M4Properties.RecallSend retry = new M4Properties.RecallSend(true, Duration.ofSeconds(30), Duration.ofSeconds(30), 50,
                Duration.ofSeconds(15), Duration.ofHours(24), Duration.ofMinutes(1), Duration.ofMinutes(30));
        var service = new RecallService(store, orders, mock(HubRecalls.class), mock(M4Events.class), tx, Clock.fixed(NOW, ZoneOffset.UTC), props,
                retry, mock(AlertService.class), rule, stepUp, ZoneOffset.UTC);

        assertThatThrownBy(() -> service.request(new RecallUseCase.Request(T, "C-1001", "pmt_1", "MISTAKE", null, "k1", "c1", "tok", "dev-1")))
                .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.code()).isEqualTo("RECALL_DAILY_LIMIT_REACHED"));
        verify(stepUp, never()).consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap());
        verify(store, never()).insert(any());
    }
}
