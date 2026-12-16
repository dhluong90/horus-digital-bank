package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.payments.application.port.out.BillerStore;
import com.horus.bap.payments.application.port.out.CoreAccounts.CoreUnavailable;
import com.horus.bap.payments.application.port.out.CoreBillers;
import com.horus.bap.payments.domain.model.Biller;
import com.horus.bap.payments.domain.model.BillerFigures;
import com.horus.bap.payments.domain.model.BillerStatus;
import com.horus.bap.payments.domain.model.SettlementMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Kiến's review of #510: the processor's list is served from a short cache, so a bill does not call the core every time. */
class ProcessorAwareBillerDirectoryTest {

    static final Biller OWN_CARD = new Biller("bank-a", "OWN-CARD", "HORUS Card", SettlementMode.ONUS, "100-900001-0", "HORUSSGSG",
            "^[0-9]{16}$", BillerStatus.ACTIVE, "OWN_CARD", "LUHN");

    static class MutableClock extends Clock {
        Instant now = Instant.parse("2026-12-16T03:00:00Z");

        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    static class Core implements CoreBillers {
        final AtomicInteger reads = new AtomicInteger();
        boolean down;

        @Override
        public List<Biller> billers(String tenantId) {
            reads.incrementAndGet();
            if (down) {
                throw new CoreUnavailable("core-acl down", null);
            }
            return List.of(OWN_CARD);
        }

        @Override
        public Optional<BillerFigures> figures(String tenantId, String billerCode, String reference) {
            return Optional.empty();
        }
    }

    private static BillerStore emptyStore() {
        return new BillerStore() {
            @Override public List<Biller> list(String tenantId, BillerStatus status) { return List.of(); }
            @Override public Optional<Biller> findByCode(String tenantId, String billerCode) { return Optional.empty(); }
        };
    }

    @Test
    void twoLookupsInsideTheTtlReadTheProcessorOnceAndALaterOneReadsAgain() {
        Core core = new Core();
        MutableClock clock = new MutableClock();
        var directory = new ProcessorAwareBillerDirectory(emptyStore(), core, Duration.ofSeconds(30), clock);

        assertThat(directory.find("bank-a", "OWN-CARD")).isPresent();
        clock.now = clock.now.plusSeconds(10);
        assertThat(directory.find("bank-a", "OWN-CARD")).isPresent();
        assertThat(core.reads).hasValue(1);

        clock.now = clock.now.plusSeconds(30);
        assertThat(directory.find("bank-a", "OWN-CARD")).isPresent();
        assertThat(core.reads).hasValue(2);
    }

    @Test
    void aFailedReadIsNeverCachedAndTheNextOneTriesAgain() {
        Core core = new Core();
        core.down = true;
        var directory = new ProcessorAwareBillerDirectory(emptyStore(), core, Duration.ofSeconds(30), new MutableClock());

        assertThatThrownBy(() -> directory.find("bank-a", "OWN-CARD")).isInstanceOf(CoreUnavailable.class);
        core.down = false;
        assertThat(directory.find("bank-a", "OWN-CARD")).isPresent();
        assertThat(core.reads).hasValue(2);
    }

    @Test
    void theCacheIsPerTenant() {
        Core core = new Core();
        var directory = new ProcessorAwareBillerDirectory(emptyStore(), core, Duration.ofSeconds(30), new MutableClock());
        directory.find("bank-a", "OWN-CARD");
        directory.find("bank-b", "OWN-CARD");
        assertThat(core.reads).hasValue(2);
    }
}
