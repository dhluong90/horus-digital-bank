package com.horus.bap.paymentprocess.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * How {@code pay-hub-submit-v1} waits for the hub's outcome (ADR-0008, #274). The bank profile's {@code hubSubmission}
 * block sets these per bank. The tick between checks is the subprocess's literal timer.
 *
 * @param statusTimeout   time after the submission before the first status query, when no event settled the order first
 * @param maxQueries      status queries before the order is marked UNKNOWN and parked for repair
 * @param pendingDeadline how long the hub may report the order pending (PDNG, stand-in) before it is parked for repair
 */
@Validated
@ConfigurationProperties("payment-process.hub-wait")
public record HubWaitProperties(@NotNull @DefaultValue("PT20S") Duration statusTimeout,
                                @Min(1) @DefaultValue("3") int maxQueries,
                                @NotNull @DefaultValue("PT30M") Duration pendingDeadline) {
}
