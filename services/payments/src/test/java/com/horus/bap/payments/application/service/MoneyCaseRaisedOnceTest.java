package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.horus.bap.payments.application.port.out.HubOrderReports;
import com.horus.bap.payments.application.port.out.MatchStore;
import com.horus.bap.payments.application.port.out.MoneyCaseStore;
import com.horus.bap.payments.application.port.out.OpsEvents;
import com.horus.bap.payments.application.port.out.RepairStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.config.OpsProperties;
import com.horus.bap.payments.domain.model.ops.MatchItem;
import com.horus.bap.payments.domain.model.ops.MatchOutcome;
import com.horus.bap.payments.domain.model.ops.MoneyCase;
import com.horus.bap.payments.domain.model.ops.OpsActor;
import com.horus.bap.payments.domain.model.ops.OpsRole;
import com.horus.bap.payments.domain.model.ops.StatusClass;
import com.horus.bap.payments.domain.model.v2.HubStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * A hub-only order of SGD 80.00 (HUB-99) becomes a money case, and its event goes out once. The clock keeps nanoseconds like a Linux
 * server, while the database keeps microseconds: deciding "new" by comparing the two instants never sent the event (review of #523).
 */
class MoneyCaseRaisedOnceTest {

    static final Instant NANOS = Instant.parse("2026-12-15T09:00:00.123456789Z");
    static final Instant MICROS = Instant.parse("2026-12-15T09:00:00.123456Z");
    static final OpsActor AISHA = new OpsActor("aisha", "Aisha", Set.of(OpsRole.MAKER));

    private final MatchStore store = mock(MatchStore.class);
    private final MoneyCaseStore moneyCases = mock(MoneyCaseStore.class);
    private final OpsEvents events = mock(OpsEvents.class);

    private MatchService service() {
        Transactions tx = new Transactions() {
            @Override
            public <T> T inTransaction(Supplier<T> work) {
                return work.get();
            }
        };
        MatchItem item = new MatchItem("mit_1", MatchOutcome.HUB_ONLY, null, "E2E-HUB-99", "HUB-99", null, null, HubStatus.ACSC, StatusClass.SETTLED,
                "SGD", 8000, "SGD", 8000L, NANOS, null, "The hub holds an order we have no record of.", null, null);
        when(store.findItem(anyString(), anyString())).thenReturn(Optional.of(item));
        when(store.findItemForUpdate(anyString(), anyString())).thenReturn(Optional.of(item));
        return new MatchService(store, mock(HubOrderReports.class), null, mock(RepairStore.class), moneyCases, events, tx,
                defaults(), Clock.fixed(NANOS, ZoneOffset.UTC), ZoneId.of("Asia/Singapore"));
    }

    /** Every value at its default, as a bank that sets nothing gets them. */
    private static OpsProperties defaults() {
        return new org.springframework.boot.context.properties.bind.Binder(
                new org.springframework.boot.context.properties.source.MapConfigurationPropertySource(java.util.Map.of()))
                .bindOrCreate("payments.ops", OpsProperties.class);
    }

    private static MoneyCase made() {
        return new MoneyCase("bank-a", "mny_1", MoneyCase.Source.MATCH, "mit_1", null, "HUB-99", "SGD", 8000L, "Payments Operations", true,
                MICROS.plusSeconds(86400), true, "note", "aisha", "Aisha", MICROS);
    }

    @Test
    void theCallThatStoresTheCaseRaisesTheEventEvenWhenTheClockHasNanoseconds() {
        when(moneyCases.insertOnce(any())).thenReturn(new MoneyCaseStore.Stored(made(), true));
        service().openMoneyCase("bank-a", "mit_1", AISHA, "note", "corr-1");
        verify(events, times(1)).moneyCaseRaised(any(), eq("corr-1"));
        verify(moneyCases).audit(eq("bank-a"), eq("MONEY_CASE_RAISED"), eq("mny_1"), eq("aisha"), eq("Aisha"), eq("MAKER"), anyString(), any());
    }

    @Test
    void aReplayStoresNothingNewAndSendsNoSecondEvent() {
        when(moneyCases.insertOnce(any())).thenReturn(new MoneyCaseStore.Stored(made(), false));
        var linked = service().openMoneyCase("bank-a", "mit_1", AISHA, "note", "corr-2");
        assertThat(linked.moneyCase().moneyCaseId()).isEqualTo("mny_1");
        verify(events, never()).moneyCaseRaised(any(), anyString());
        verify(moneyCases, never()).audit(anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any());
    }
}
