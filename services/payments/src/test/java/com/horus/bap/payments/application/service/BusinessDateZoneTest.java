package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.in.OrderUseCase;
import com.horus.bap.payments.application.port.out.EventPublisher;
import com.horus.bap.payments.application.port.out.OrderStore;
import com.horus.bap.payments.domain.model.PaymentOrder;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * The business date of an order is the calendar day in the bank's business zone (Asia/Singapore for the demo bank), whatever zone the clock
 * or the JVM runs in (#543). The clock is fixed, so the result does not depend on when the test runs.
 */
class BusinessDateZoneTest {

    private static final ZoneId SINGAPORE = ZoneId.of("Asia/Singapore");

    private static LocalDate businessDateAt(String utcInstant, Clock clockZone) {
        OrderStore store = mock(OrderStore.class);
        when(store.find(anyString(), anyString())).thenReturn(Optional.empty());
        Clock clock = Clock.fixed(Instant.parse(utcInstant), clockZone.getZone());
        var service = new OrderService(store, mock(EventPublisher.class), clock, SINGAPORE);

        service.create(new OrderUseCase.Create("bank-a", "pmt_01JD0000000000000000BDATE1", "SG_FAST_ACCOUNT", "C-1001", "100-200001-1",
                "0123456789", Money.ofMinor("SGD", 25_000), null, "E2E-BDATE", "7c9e6679-7425-40de-944b-e07fc1f90a01", "corr-1"));

        var order = ArgumentCaptor.forClass(PaymentOrder.class);
        verify(store).insert(order.capture());
        return order.getValue().businessDate();
    }

    @Test
    void BD_001_at_2330_utc_the_bank_is_already_on_the_next_singapore_day() {
        // 22 Dec 23:30 UTC is 23 Dec 07:30 in Singapore.
        assertThat(businessDateAt("2026-12-22T23:30:00Z", Clock.systemUTC())).isEqualTo(LocalDate.of(2026, 12, 23));
    }

    @Test
    void BD_002_at_1630_utc_it_is_00_30_in_singapore_on_the_next_day() {
        // 22 Dec 16:30 UTC is 23 Dec 00:30 in Singapore.
        assertThat(businessDateAt("2026-12-22T16:30:00Z", Clock.systemUTC())).isEqualTo(LocalDate.of(2026, 12, 23));
    }

    @Test
    void BD_003_at_1559_utc_it_is_still_the_same_singapore_day_and_the_clock_zone_does_not_matter() {
        assertThat(businessDateAt("2026-12-22T15:59:00Z", Clock.systemUTC())).isEqualTo(LocalDate.of(2026, 12, 22));
        assertThat(businessDateAt("2026-12-22T16:00:00Z", Clock.system(ZoneOffset.ofHours(-10)))).isEqualTo(LocalDate.of(2026, 12, 23));
    }
}
