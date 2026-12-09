package com.horus.bap.paymentprocess.config;

import com.horus.bap.paymentprocess.application.service.OrderV2StepsService.HubWaitPolicy;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.Map;
import java.util.function.Supplier;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * How {@code pay-hub-submit-v1} waits for the hub's outcome (ADR-0008, #274, #285). The values below are the defaults;
 * {@code tenants.<tenantId>} overrides any of them for one bank. The engine timer of the subprocess beats every five
 * seconds (engine timers are literal); a beat reads the order only when the tenant's tick has passed, so a tick is in
 * effect rounded up to the next beat. Each value has a ceiling (see {@link HubWaitPolicy}), checked for the defaults and
 * every tenant at startup.
 *
 * @param statusTimeout   time after the submission before the first status query, when no event settled the order first;
 *                        also how long an order may stay unsubmitted before it goes to repair
 * @param maxQueries      status queries before the order is marked UNKNOWN and parked for repair
 * @param pendingDeadline how long the hub may report the order pending (PDNG, stand-in) before it is parked for repair
 * @param tick            time between two reads of a waiting order; also the spacing of the status queries
 * @param pendingTick     time between two reads while the hub reports the order pending
 * @param tenants         per-tenant overrides, keyed by tenant id
 */
@Validated
@ConfigurationProperties("payment-process.hub-wait")
public record HubWaitProperties(@NotNull @DurationMin(seconds = 1) @DefaultValue("PT20S") Duration statusTimeout,
                                @Min(1) @DefaultValue("3") int maxQueries,
                                @NotNull @DurationMin(seconds = 1) @DefaultValue("PT30M") Duration pendingDeadline,
                                @NotNull @DurationMin(seconds = 1) @DefaultValue("PT10S") Duration tick,
                                @NotNull @DurationMin(seconds = 1) @DefaultValue("PT1M") Duration pendingTick,
                                Map<String, @Valid TenantHubWait> tenants) {

    /**
     * Builds the default policy and every tenant's policy at binding time, so a value out of bounds (see
     * {@link HubWaitPolicy}) stops the service at startup instead of surfacing on the first payment of that bank.
     */
    public HubWaitProperties {
        tenants = tenants == null ? Map.of() : Map.copyOf(tenants);
        if (statusTimeout != null && pendingDeadline != null && tick != null && pendingTick != null) {
            HubWaitPolicy defaults = check("payment-process.hub-wait",
                    () -> new HubWaitPolicy(statusTimeout, maxQueries, pendingDeadline, tick, pendingTick));
            tenants.forEach((id, t) -> check("payment-process.hub-wait.tenants." + id, () -> merge(defaults, t)));
        }
    }

    /**
     * One tenant's overrides; a value left out takes the default.
     *
     * @param statusTimeout   overrides {@code status-timeout}
     * @param maxQueries      overrides {@code max-queries}
     * @param pendingDeadline overrides {@code pending-deadline}
     * @param tick            overrides {@code tick}
     * @param pendingTick     overrides {@code pending-tick}
     */
    public record TenantHubWait(@DurationMin(seconds = 1) Duration statusTimeout, @Min(1) Integer maxQueries,
                                @DurationMin(seconds = 1) Duration pendingDeadline, @DurationMin(seconds = 1) Duration tick,
                                @DurationMin(seconds = 1) Duration pendingTick) {
    }

    /** The policy for one tenant: its overrides over the defaults. */
    public HubWaitPolicy policyFor(String tenantId) {
        HubWaitPolicy defaults = new HubWaitPolicy(statusTimeout, maxQueries, pendingDeadline, tick, pendingTick);
        TenantHubWait t = tenantId == null ? null : tenants.get(tenantId);
        return t == null ? defaults : merge(defaults, t);
    }

    private static HubWaitPolicy merge(HubWaitPolicy d, TenantHubWait t) {
        return new HubWaitPolicy(or(t.statusTimeout(), d.statusTimeout()), t.maxQueries() == null ? d.maxQueries() : t.maxQueries(),
                or(t.pendingDeadline(), d.pendingDeadline()), or(t.tick(), d.tick()), or(t.pendingTick(), d.pendingTick()));
    }

    private static HubWaitPolicy check(String prefix, Supplier<HubWaitPolicy> policy) {
        try {
            return policy.get();
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(prefix + ": " + e.getMessage());
        }
    }

    private static Duration or(Duration override, Duration fallback) {
        return override == null ? fallback : override;
    }
}
