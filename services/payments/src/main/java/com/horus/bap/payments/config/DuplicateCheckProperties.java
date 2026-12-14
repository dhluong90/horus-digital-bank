package com.horus.bap.payments.config;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Duplicate payment check (#303, D-103). The window mirrors the bank profile value {@code duplicateCheck.windowMinutes}; the caller
 * never chooses it, so a request cannot widen or narrow what counts as a repeat.
 *
 * @param window how far back an earlier identical payment of the same customer still counts as a repeat; our choice (10 minutes),
 *               not a regulated figure; between one second and one day
 */
@Validated
@ConfigurationProperties("payments.duplicate-check")
public record DuplicateCheckProperties(@NotNull @DefaultValue("PT10M") Duration window) {

    public static final Duration MAX_WINDOW = Duration.ofDays(1);

    public DuplicateCheckProperties {
        if (window != null && (window.compareTo(Duration.ofSeconds(1)) < 0 || window.compareTo(MAX_WINDOW) > 0)) {
            throw new IllegalArgumentException("payments.duplicate-check.window must be between PT1S and P1D, was " + window);
        }
    }
}
