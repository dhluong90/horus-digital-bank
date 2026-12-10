package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.payments.application.port.in.ProxyLookupUseCase.Create;
import com.horus.bap.payments.application.port.out.ProxyLookupBudget;
import com.horus.bap.payments.application.port.out.ProxyLookupStore;
import com.horus.bap.payments.domain.model.ProxyLookup;
import com.horus.bap.payments.domain.model.ProxyLookupStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ProxyLookupServiceTest {

    /** The defaults of {@code payments.proxy-lookup}: 15 minutes validity, 10 lookups a minute. */
    private static final ProxyLookupPolicy POLICY = new ProxyLookupPolicy(Duration.ofMinutes(15), 10, Duration.ofMinutes(1));

    private static final class InMemoryBudget implements ProxyLookupBudget {
        private final Map<String, Instant> windows = new HashMap<>();
        private final Map<String, Integer> used = new HashMap<>();

        @Override
        public int recordAttempt(String tenantId, String partyId, Instant windowStart) {
            String key = tenantId + ":" + partyId;
            if (!windowStart.equals(windows.get(key))) {
                windows.put(key, windowStart);
                used.put(key, 0);
            }
            return used.merge(key, 1, Integer::sum);
        }
    }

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
        ProxyLookupService service = new ProxyLookupService(store, new InMemoryBudget(), POLICY, clock,
            () -> String.format("%026d", seq.incrementAndGet()));

        ProxyLookup created = service.create(new Create(
            "bank-a", null, "C-1001", null, "MOBILE", "+6591234567",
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
            "bank-a", null, "C-1001", null, "UEN", "200012345A",
            "OCBCSGSG", "5012345678", "ACME PTE LTD", false, clock.instant().plusSeconds(60)));
        clock.advanceSeconds(61);

        assertThat(service.get("bank-a", expiring.lookupId()).status()).isEqualTo(ProxyLookupStatus.EXPIRED);
        assertThatThrownBy(() -> service.confirm("bank-a", expiring.lookupId()))
            .isInstanceOf(ProxyLookupExpired.class);
    }

    private static ProxyLookupService service(MutableClock clock, InMemoryProxyLookupStore store) {
        AtomicInteger seq = new AtomicInteger();
        return new ProxyLookupService(store, new InMemoryBudget(), POLICY, clock, () -> String.format("%026d", seq.incrementAndGet()));
    }

    @Test
    void theEleventhLookupOfOnePartyInAMinuteIsRefusedWithTheSecondsToWait() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-09T09:00:20Z"));
        ProxyLookupService service = service(clock, new InMemoryProxyLookupStore());

        for (int i = 0; i < 10; i++) {
            service.spendLookupBudget("bank-a", "C-1001");
        }
        assertThatThrownBy(() -> service.spendLookupBudget("bank-a", "C-1001"))
            .isInstanceOfSatisfying(ProxyLookupRateLimited.class, e -> assertThat(e.retryAfterSeconds()).isEqualTo(40));

        // Another party, and the same party id in another tenant, have their own budget
        service.spendLookupBudget("bank-a", "C-2002");
        service.spendLookupBudget("bank-b", "C-1001");

        // The next minute starts a new window
        clock.advanceSeconds(40);
        service.spendLookupBudget("bank-a", "C-1001");
    }

    @Test
    void aLookupMadeNowIsValidForTheConfiguredFifteenMinutes() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-09T09:00:00Z"));
        assertThat(service(clock, new InMemoryProxyLookupStore()).defaultExpiry()).isEqualTo(Instant.parse("2026-12-09T09:15:00Z"));
    }

    @Test
    void anOrderMayUseOnlyAConfirmedResolveModeLookupOfItsOwnParty() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-09T09:00:00Z"));
        InMemoryProxyLookupStore store = new InMemoryProxyLookupStore();
        ProxyLookupService service = service(clock, store);
        Instant expiry = service.defaultExpiry();

        ProxyLookup resolved = service.create(new Create("bank-a", null, "C-1001", "PAYNOW_MOBILE", "MOBILE", "+6591234567",
            "DBSSSGSG", "7171-998877-01", "TAN W** M***", false, expiry));
        ProxyLookup recorded = service.create(new Create("bank-a", null, "C-1001", null, "MOBILE", "+6591234567",
            "DBSSSGSG", "7171-998877-01", "TAN W** M***", false, expiry));

        // Not yet confirmed: no name check
        assertThatThrownBy(() -> service.requireUsable("bank-a", resolved.lookupId(), "C-1001", true))
            .isInstanceOf(NameCheckRequired.class);
        service.confirm("bank-a", resolved.lookupId());
        service.confirm("bank-a", recorded.lookupId());

        assertThat(service.requireUsable("bank-a", resolved.lookupId(), "C-1001", true).lookupId()).isEqualTo(resolved.lookupId());
        // Another party's order, another tenant, an unknown id: one answer
        assertThatThrownBy(() -> service.requireUsable("bank-a", resolved.lookupId(), "C-2002", true))
            .isInstanceOf(ProxyLookupMismatch.class);
        assertThatThrownBy(() -> service.requireUsable("bank-b", resolved.lookupId(), "C-1001", true))
            .isInstanceOf(ProxyLookupMismatch.class);
        assertThatThrownBy(() -> service.requireUsable("bank-a", "pxl_unknown", "C-1001", false))
            .isInstanceOf(ProxyLookupMismatch.class);
        // A record-mode lookup never satisfies nameCheck: REQUIRED, but may still be quoted where no name check is required
        assertThatThrownBy(() -> service.requireUsable("bank-a", recorded.lookupId(), "C-1001", true))
            .isInstanceOf(NameCheckRequired.class);
        assertThat(service.requireUsable("bank-a", recorded.lookupId(), "C-1001", false).isRecordMode()).isTrue();
        // An expired name check no longer counts
        clock.advanceSeconds(15 * 60);
        assertThatThrownBy(() -> service.requireUsable("bank-a", resolved.lookupId(), "C-1001", true))
            .isInstanceOf(NameCheckRequired.class);
    }

    @Test
    void theWindowIsAlignedSoEveryReplicaCountsIntoTheSameOne() {
        assertThat(POLICY.windowStart(Instant.parse("2026-12-09T09:00:59.900Z"))).isEqualTo(Instant.parse("2026-12-09T09:00:00Z"));
        assertThat(POLICY.secondsToWindowEnd(Instant.parse("2026-12-09T09:00:59.900Z"))).isEqualTo(1);
        assertThat(POLICY.secondsToWindowEnd(Instant.parse("2026-12-09T09:00:00Z"))).isEqualTo(60);
    }
}
