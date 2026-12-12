package com.horus.bap.paymentprocess.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.Map;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * How long the process waits for the customer's step-up before the order expires (#409, payment-flow-design: 300 s). The
 * engine timer of {@code payment-order} beats every five seconds (engine timers are literal); a beat expires the order
 * only when the window has passed, so the window is in effect rounded up to the next beat. Ceiling: 30 minutes, so a typo
 * cannot hold a daily-limit reservation for days.
 *
 * @param timeout default window
 * @param maxRefusedSigns refused signs (a token iam refused) one order accepts; the order then expires with
 *                        STEP_UP_ATTEMPTS_EXCEEDED, because payments has no state between PENDING_AUTH and EXPIRED
 * @param tokenPrefix prefix of a step-up token as iam issues it; anything else is refused before the process is told
 * @param requirementRetention how long a {@code prc_step_up_requirement} row is kept; every insert deletes older rows
 * @param tenants per-tenant windows keyed by tenant id
 */
@Validated
@ConfigurationProperties("payment-process.step-up")
public record StepUpWaitProperties(@NotNull @DurationMin(seconds = 5) @DefaultValue("PT5M") Duration timeout,
                                   @NotBlank @DefaultValue("sut_") String tokenPrefix,
                                   @Min(1) @DefaultValue("3") int maxRefusedSigns,
                                   @NotNull @DurationMin(days = 1) @DefaultValue("P90D") Duration requirementRetention,
                                   Map<String, Duration> tenants) {

    public static final Duration MAX = Duration.ofMinutes(30);

    public StepUpWaitProperties {
        tenants = tenants == null ? Map.of() : Map.copyOf(tenants);
        if (timeout != null && timeout.compareTo(MAX) > 0) {
            throw new IllegalArgumentException("payment-process.step-up.timeout must be at most " + MAX + ", was " + timeout);
        }
        tenants.forEach((id, d) -> {
            if (d == null || d.compareTo(Duration.ofSeconds(5)) < 0 || d.compareTo(MAX) > 0) {
                throw new IllegalArgumentException("payment-process.step-up.tenants." + id + " must be between PT5S and " + MAX);
            }
        });
    }

    public Duration windowFor(String tenantId) {
        Duration d = tenantId == null ? null : tenants.get(tenantId);
        return d == null ? timeout : d;
    }
}
