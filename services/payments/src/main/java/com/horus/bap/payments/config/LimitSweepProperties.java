package com.horus.bap.payments.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Expiry sweep of daily-limit reservations (#160).
 *
 * @param enabled      runs the sweep job; reservations are still expired lazily on the next reserve when off
 * @param interval     pause between two runs
 * @param initialDelay wait after start-up before the first run
 * @param batch        most reservations one run expires
 */
@Validated
@ConfigurationProperties("payments.limits.expiry-sweep")
public record LimitSweepProperties(@DefaultValue("true") boolean enabled,
                                   @NotNull @DefaultValue("PT30S") Duration interval,
                                   @NotNull @DefaultValue("PT30S") Duration initialDelay,
                                   @Min(1) @Max(1000) @DefaultValue("100") int batch) {
}
