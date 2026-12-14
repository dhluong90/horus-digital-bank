package com.horus.bap.paymentprocess.config;

import com.horus.bap.paymentprocess.application.service.DuplicateStepsService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.Map;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * The repeat-payment warning of {@code payment-order} (#303, rule set {@code pay-duplicate-check}, D-103). The values mirror the bank
 * profile ({@code features.duplicateCheck} and {@code duplicateCheck.windowMinutes}, {@code duplicateCheck.answerSeconds}); a bank
 * changes them with the profile, not with code. The answer window is checked on the engine's five-second beat, so it is in effect
 * rounded up to the next beat.
 *
 * @param enabled       the {@code duplicateCheck} feature flag; off means no payment is ever held for a repeat
 * @param window        how far back an earlier payment of the same customer, to the same payee, of the same amount and type, from the same
 *                      account, still counts as a repeat; our choice (10 minutes), not a regulated figure
 * @param answerTimeout how long the customer has to confirm or decline before the payment ends without being sent
 * @param promptRetention how long a {@code prc_duplicate_prompt} row is kept; every insert deletes older rows
 * @param tenants       per-tenant overrides, keyed by tenant id; a value left out takes the default
 */
@Validated
@ConfigurationProperties("payment-process.duplicate")
public record DuplicateProperties(@DefaultValue("true") boolean enabled,
                                  @NotNull @DurationMin(seconds = 1) @DefaultValue("PT10M") Duration window,
                                  @NotNull @DurationMin(seconds = 5) @DefaultValue("PT5M") Duration answerTimeout,
                                  @NotNull @DurationMin(days = 1) @DefaultValue("P90D") Duration promptRetention,
                                  Map<String, @Valid Tenant> tenants) implements DuplicateStepsService.Policy {

    /** Longest window of an earlier payment; payments refuses more than a day by default. */
    public static final Duration MAX_WINDOW = Duration.ofDays(1);
    /** Longest time a payment waits for the answer, so a typo cannot hold an order for days. */
    public static final Duration MAX_ANSWER = Duration.ofMinutes(30);

    public DuplicateProperties {
        tenants = tenants == null ? Map.of() : Map.copyOf(tenants);
        check("payment-process.duplicate", window, answerTimeout);
        tenants.forEach((id, t) -> check("payment-process.duplicate.tenants." + id, t == null || t.window() == null ? window : t.window(),
                t == null || t.answerTimeout() == null ? answerTimeout : t.answerTimeout()));
    }

    /**
     * One tenant's overrides.
     *
     * @param enabled       overrides {@code enabled}
     * @param window        overrides {@code window}
     * @param answerTimeout overrides {@code answer-timeout}
     */
    public record Tenant(Boolean enabled, Duration window, Duration answerTimeout) {
    }

    private static void check(String where, Duration window, Duration answer) {
        if (window != null && (window.compareTo(Duration.ofSeconds(1)) < 0 || window.compareTo(MAX_WINDOW) > 0)) {
            throw new IllegalArgumentException(where + ".window must be between PT1S and " + MAX_WINDOW + ", was " + window);
        }
        if (answer != null && (answer.compareTo(Duration.ofSeconds(5)) < 0 || answer.compareTo(MAX_ANSWER) > 0)) {
            throw new IllegalArgumentException(where + ".answer-timeout must be between PT5S and " + MAX_ANSWER + ", was " + answer);
        }
    }

    @Override
    public boolean enabled(String tenantId) {
        Tenant t = tenantId == null ? null : tenants.get(tenantId);
        return t != null && t.enabled() != null ? t.enabled() : enabled;
    }

    @Override
    public Duration window(String tenantId) {
        Tenant t = tenantId == null ? null : tenants.get(tenantId);
        return t != null && t.window() != null ? t.window() : window;
    }

    @Override
    public Duration answerTimeout(String tenantId) {
        Tenant t = tenantId == null ? null : tenants.get(tenantId);
        return t != null && t.answerTimeout() != null ? t.answerTimeout() : answerTimeout;
    }
}
