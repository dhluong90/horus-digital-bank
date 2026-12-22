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
 * it (when unset: {@code batchSize} x the longest one post can last plus {@code leaseMargin}, so a slow payments never lets another pass take a
 * row still waiting its turn; when set it must be at least that long); {@code maxAttempts} is how many posts a decision gets before it is dead-lettered;
 * {@code initialBackoff} is the wait after the first failure and doubles each time up to {@code maxBackoff}.
 */
@Validated
@ConfigurationProperties("payment-process.rule-decisions")
public record RuleDecisionProperties(
        @DefaultValue("true") boolean relayEnabled,
        @DefaultValue("2s") @NotNull Duration sweepInterval,
        @DefaultValue("10") @Min(1) int batchSize,
        Duration lease,
        @DefaultValue("30s") @NotNull Duration leaseMargin,
        @DefaultValue("8") @Min(1) int maxAttempts,
        @DefaultValue("5s") @NotNull Duration initialBackoff,
        @DefaultValue("10m") @NotNull Duration maxBackoff) {

    /** The lease to use given the longest one post can last (connect plus read timeout); fails startup when a set lease is shorter than a batch needs. */
    public Duration effectiveLease(Duration longestPost) {
        Duration needed = longestPost.multipliedBy(batchSize).plus(leaseMargin);
        if (lease == null) {
            return needed;
        }
        if (lease.compareTo(needed) < 0) {
            throw new IllegalStateException("payment-process.rule-decisions.lease " + lease + " is shorter than batch-size " + batchSize
                    + " x (connect + read timeout) + lease-margin = " + needed + "; raise the lease, lower the batch or leave the lease unset");
        }
        return lease;
    }
}
