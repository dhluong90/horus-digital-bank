package com.horus.bap.paymentprocess.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.paymentprocess.application.service.OrderV2StepsService.HubWaitPolicy;
import com.horus.bap.paymentprocess.config.HubWaitProperties;
import com.horus.bap.paymentprocess.config.HubWaitProperties.TenantHubWait;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The tick of the hub wait (#285): when a beat of the engine timer reads the order, and which tenant gets which settings.
 * bank-a keeps the defaults (read every 10 s, every minute while pending); bank-b, a bank whose hub settles slowly, reads
 * every 30 s and every 5 minutes while pending.
 */
class HubWaitTickTest {

    static final Instant LAST_READ = Instant.parse("2026-12-09T09:00:00Z");

    static final HubWaitProperties PROPS = new HubWaitProperties(Duration.ofSeconds(20), 3, Duration.ofMinutes(30),
            Duration.ofSeconds(10), Duration.ofMinutes(1),
            Map.of("bank-b", new TenantHubWait(null, null, null, Duration.ofSeconds(30), Duration.ofMinutes(5))));

    private static OrderV2StepsService at(Instant now) {
        return new OrderV2StepsService(null, null, PROPS::policyFor, Clock.fixed(now, ZoneOffset.UTC));
    }

    @Test
    void theFirstBeatAlwaysReads() {
        assertThat(at(LAST_READ).hubTickDue("bank-a", null, false)).isTrue();
    }

    @Test
    void aBeatBeforeTheTickDoesNotReadAndTheBeatAtTheTickDoes() {
        assertThat(at(LAST_READ.plusSeconds(5)).hubTickDue("bank-a", LAST_READ, false)).isFalse();
        assertThat(at(LAST_READ.plusSeconds(10)).hubTickDue("bank-a", LAST_READ, false)).isTrue();
    }

    @Test
    void aPendingOrderIsReadOnThePendingTick() {
        assertThat(at(LAST_READ.plusSeconds(55)).hubTickDue("bank-a", LAST_READ, true)).isFalse();
        assertThat(at(LAST_READ.plusSeconds(60)).hubTickDue("bank-a", LAST_READ, true)).isTrue();
    }

    @Test
    void aTenantOverrideWinsOverTheDefault() {
        assertThat(at(LAST_READ.plusSeconds(20)).hubTickDue("bank-b", LAST_READ, false)).isFalse();
        assertThat(at(LAST_READ.plusSeconds(30)).hubTickDue("bank-b", LAST_READ, false)).isTrue();
        assertThat(at(LAST_READ.plusSeconds(240)).hubTickDue("bank-b", LAST_READ, true)).isFalse();
    }

    @Test
    void aTenantOverrideKeepsTheDefaultsItLeavesOut() {
        HubWaitPolicy b = PROPS.policyFor("bank-b");
        assertThat(b.statusTimeout()).isEqualTo(Duration.ofSeconds(20));
        assertThat(b.maxQueries()).isEqualTo(3);
        assertThat(b.pendingDeadline()).isEqualTo(Duration.ofMinutes(30));
        assertThat(b.tick()).isEqualTo(Duration.ofSeconds(30));
    }

    @Test
    void aTenantWithoutSettingsGetsTheDefaults() {
        assertThat(PROPS.policyFor("bank-z")).isEqualTo(new HubWaitPolicy(Duration.ofSeconds(20), 3, Duration.ofMinutes(30),
                Duration.ofSeconds(10), Duration.ofMinutes(1)));
    }

    @Test
    void aZeroTickIsRefused() {
        assertThatThrownBy(() -> new HubWaitPolicy(Duration.ofSeconds(20), 3, Duration.ofMinutes(30), Duration.ZERO,
                Duration.ofMinutes(1))).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("tick");
    }
}
