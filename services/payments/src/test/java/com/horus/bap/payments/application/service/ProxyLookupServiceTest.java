package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.payments.application.port.in.ProxyLookupUseCase.Create;
import com.horus.bap.payments.application.port.out.ProxyLookupStore;
import com.horus.bap.payments.domain.model.ProxyLookup;
import com.horus.bap.payments.domain.model.ProxyLookupStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ProxyLookupServiceTest {

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant initial) {
            this.now = initial;
        }

        void advanceSeconds(long seconds) {
            this.now = this.now.plusSeconds(seconds);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private static final class InMemoryProxyLookupStore implements ProxyLookupStore {
        private final Map<String, ProxyLookup> rows = new HashMap<>();

        @Override
        public void insert(ProxyLookup lookup) {
            rows.put(lookup.tenantId() + ":" + lookup.lookupId(), lookup);
        }

        @Override
        public Optional<ProxyLookup> find(String tenantId, String lookupId) {
            return Optional.ofNullable(rows.get(tenantId + ":" + lookupId));
        }

        @Override
        public Optional<ProxyLookup> findForUpdate(String tenantId, String lookupId) {
            return find(tenantId, lookupId);
        }

        @Override
        public void update(ProxyLookup lookup) {
            rows.put(lookup.tenantId() + ":" + lookup.lookupId(), lookup);
        }
    }

    @Test
    void confirmsOnceAndRefusesSecondConfirmOrExpiredLookup() {
        MutableClock clock = new MutableClock(Instant.parse("2026-11-29T01:00:00Z"));
        InMemoryProxyLookupStore store = new InMemoryProxyLookupStore();
        AtomicInteger seq = new AtomicInteger();
        ProxyLookupService service = new ProxyLookupService(store, clock, () -> String.format("%026d", seq.incrementAndGet()));

        ProxyLookup created = service.create(new Create(
            "bank-a", null, "C-1001", "PAYNOW_MOBILE", "+6591234567",
            "DBSSSGSG", "7171-998877-01", "BEN L**", false, clock.instant().plusSeconds(300)));
        assertThat(created.status()).isEqualTo(ProxyLookupStatus.PENDING);

        ProxyLookup confirmed = service.confirm("bank-a", created.lookupId());
        assertThat(confirmed.status()).isEqualTo(ProxyLookupStatus.CONFIRMED);
        assertThat(confirmed.confirmedAt()).isEqualTo(clock.instant());

        assertThatThrownBy(() -> service.confirm("bank-a", created.lookupId()))
            .isInstanceOf(ProxyLookupAlreadyConfirmed.class);
        assertThatThrownBy(() -> service.confirm("bank-b", created.lookupId()))
            .isInstanceOf(ProxyLookupNotFound.class);

        ProxyLookup expiring = service.create(new Create(
            "bank-a", null, "C-1001", "PAYNOW_UEN", "200012345A",
            "OCBCSGSG", "5012345678", "ACME PTE LTD", false, clock.instant().plusSeconds(60)));
        clock.advanceSeconds(61);

        assertThat(service.get("bank-a", expiring.lookupId()).status()).isEqualTo(ProxyLookupStatus.EXPIRED);
        assertThatThrownBy(() -> service.confirm("bank-a", expiring.lookupId()))
            .isInstanceOf(ProxyLookupExpired.class);
    }
}
