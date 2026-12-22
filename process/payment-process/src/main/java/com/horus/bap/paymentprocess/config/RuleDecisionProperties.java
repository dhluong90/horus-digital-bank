package com.horus.bap.paymentprocess.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * How rule decisions reach the payments trace (#329). {@code relayEnabled} turns the background sender on; {@code sweepInterval} is how often
 * it looks; {@code batchSize} is how many decisions one pass sends; {@code lease} is how long a taken row is left before another pass may take
 * it (longer than one post can last); {@code maxAttempts} is how many posts a decision gets before it is dead-lettered;
 * {@code initialBackoff} is the wait after the first failure and doubles each time up to {@code maxBackoff}.
 */
@Validated
@ConfigurationProperties("payment-process.rule-decisions")
public record RuleDecisionProperties(
        @DefaultValue("true") boolean relayEnabled,
        @DefaultValue("2s") @NotNull Duration sweepInterval,
        @DefaultValue("50") @Min(1) int batchSize,
        @DefaultValue("1m") @NotNull Duration lease,
        @DefaultValue("8") @Min(1) int maxAttempts,
        @DefaultValue("5s") @NotNull Duration initialBackoff,
        @DefaultValue("10m") @NotNull Duration maxBackoff) {
}
