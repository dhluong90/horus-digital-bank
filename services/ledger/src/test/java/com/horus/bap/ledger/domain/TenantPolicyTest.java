package com.horus.bap.ledger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.ledger.domain.model.TenantPolicy;
import java.time.Instant;
import java.time.LocalTime;
import org.junit.jupiter.api.Test;

class TenantPolicyTest {

    @Test
    void openDefaultIsOpenEverywhereAndRejectsWhenClosed() {
        TenantPolicy policy = TenantPolicy.openDefault("bank-a");
        assertThat(policy.timeZone()).isEqualTo("Asia/Singapore");
        assertThat(policy.isClosedAt(Instant.parse("2026-11-29T15:45:00Z"))).isFalse();
        assertThat(policy.rejectsWhenClosed()).isTrue();
    }

    @Test
    void explicitCobOpenClosesImmediately() {
        TenantPolicy policy = new TenantPolicy("bank-a", "Asia/Singapore", true, null, null, "REJECT");
        assertThat(policy.isClosedAt(Instant.parse("2026-11-29T04:00:00Z"))).isTrue();
    }

    @Test
    void sameDayWindowRespectsTenantTimeZone() {
        // Asia/Singapore is UTC+8; 22:00-23:30 SGT = 14:00-15:30 UTC
        TenantPolicy policy = new TenantPolicy("bank-a", "Asia/Singapore", false,
                LocalTime.of(22, 0), LocalTime.of(23, 30), "REJECT");
        assertThat(policy.isClosedAt(Instant.parse("2026-11-29T13:59:00Z"))).isFalse();
        assertThat(policy.isClosedAt(Instant.parse("2026-11-29T14:00:00Z"))).isTrue();
        assertThat(policy.isClosedAt(Instant.parse("2026-11-29T15:29:00Z"))).isTrue();
        assertThat(policy.isClosedAt(Instant.parse("2026-11-29T15:30:00Z"))).isFalse();
    }

    @Test
    void midnightCrossingWindowClosesAcrossDateBoundary() {
        // 23:30-00:30 SGT = 15:30-16:30 UTC
        TenantPolicy policy = new TenantPolicy("bank-a", "Asia/Singapore", false,
                LocalTime.of(23, 30), LocalTime.of(0, 30), "STAND_IN");
        assertThat(policy.isClosedAt(Instant.parse("2026-11-29T15:29:00Z"))).isFalse();
        assertThat(policy.isClosedAt(Instant.parse("2026-11-29T15:45:00Z"))).isTrue();
        assertThat(policy.isClosedAt(Instant.parse("2026-11-29T16:15:00Z"))).isTrue();
        assertThat(policy.isClosedAt(Instant.parse("2026-11-29T16:30:00Z"))).isFalse();
        assertThat(policy.rejectsWhenClosed()).isFalse();
    }

    @Test
    void rejectsInvalidZoneOrPolicyMode() {
        assertThatThrownBy(() -> new TenantPolicy("bank-a", "Mars/Olympus", false, null, null, "REJECT"))
                .isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> new TenantPolicy("bank-a", "Asia/Singapore", false, null, null, "QUEUE"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
