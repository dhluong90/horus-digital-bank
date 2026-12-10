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
 * every 30 s, every 5 minutes while pending, and starts querying after a minute.
 */
class HubWaitTickTest {

    static final Instant LAST_READ = Instant.parse("2026-12-09T09:00:00Z");

    static final HubWaitProperties PROPS = new HubWaitProperties(Duration.ofSeconds(20), 3, Duration.ofMinutes(30),
            Duration.ofSeconds(10), Duration.ofMinutes(1),
            Map.of("bank-b", new TenantHubWait(Duration.ofMinutes(1), null, null, Duration.ofSeconds(30), Duration.ofMinutes(5))));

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
        assertThat(b.statusTimeout()).isEqualTo(Duration.ofMinutes(1));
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

    // ---- ceilings (#285 review): a typo such as PT30D for PT30M must stop the service, not strand an order ----------

    private static HubWaitProperties defaults(Duration statusTimeout, int maxQueries, Duration pendingDeadline, Duration tick,
                                              Duration pendingTick) {
        return new HubWaitProperties(statusTimeout, maxQueries, pendingDeadline, tick, pendingTick, Map.of());
    }

    @Test
    void aPendingDeadlineOfThirtyDaysIsRefused() {
        assertThatThrownBy(() -> defaults(Duration.ofSeconds(20), 3, Duration.ofDays(30), Duration.ofSeconds(10), Duration.ofMinutes(1)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("payment-process.hub-wait: pendingDeadline must be at most PT24H");
    }

    @Test
    void aStatusTimeoutAboveTenMinutesIsRefused() {
        assertThatThrownBy(() -> defaults(Duration.ofMinutes(11), 3, Duration.ofMinutes(30), Duration.ofSeconds(10), Duration.ofMinutes(1)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("statusTimeout must be at most PT10M");
    }

    @Test
    void aTickOrPendingTickAboveFiveMinutesIsRefused() {
        assertThatThrownBy(() -> defaults(Duration.ofMinutes(10), 3, Duration.ofMinutes(30), Duration.ofMinutes(6), Duration.ofMinutes(1)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("tick must be at most PT5M");
        assertThatThrownBy(() -> defaults(Duration.ofSeconds(20), 3, Duration.ofMinutes(30), Duration.ofSeconds(10), Duration.ofMinutes(6)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("pendingTick must be at most PT5M");
    }

    @Test
    void moreThanTenQueriesIsRefused() {
        assertThatThrownBy(() -> defaults(Duration.ofSeconds(20), 11, Duration.ofMinutes(30), Duration.ofSeconds(10), Duration.ofMinutes(1)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("maxQueries must be between 1 and 10");
    }

    @Test
    void aTickLongerThanTheStatusTimeoutIsRefused() {
        assertThatThrownBy(() -> defaults(Duration.ofSeconds(20), 3, Duration.ofMinutes(30), Duration.ofSeconds(30), Duration.ofMinutes(1)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("tick PT30S must not exceed statusTimeout PT20S");
        assertThatThrownBy(() -> defaults(Duration.ofSeconds(20), 3, Duration.ofSeconds(30), Duration.ofSeconds(10), Duration.ofMinutes(1)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("pendingTick PT1M must not exceed pendingDeadline PT30S");
    }

    @Test
    void aTenantOverrideOutOfBoundsIsRefusedAtStartupAndNamesTheTenant() {
        assertThatThrownBy(() -> new HubWaitProperties(Duration.ofSeconds(20), 3, Duration.ofMinutes(30), Duration.ofSeconds(10),
                Duration.ofMinutes(1), Map.of("bank-b", new TenantHubWait(null, null, Duration.ofDays(30), null, null))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("payment-process.hub-wait.tenants.bank-b: pendingDeadline must be at most PT24H");
    }

    @Test
    void theCeilingsThemselvesAreAccepted() {
        assertThat(defaults(HubWaitPolicy.MAX_STATUS_TIMEOUT, HubWaitPolicy.MAX_QUERIES, HubWaitPolicy.MAX_PENDING_DEADLINE,
                HubWaitPolicy.MAX_TICK, HubWaitPolicy.MAX_TICK).policyFor("bank-a").maxQueries()).isEqualTo(10);
    }
}
