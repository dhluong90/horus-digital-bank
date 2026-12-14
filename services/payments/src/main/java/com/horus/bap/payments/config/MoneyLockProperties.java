package com.horus.bap.payments.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Money Lock settings (#306, D-102). {@code enabled} and {@code unlockWait} mirror the bank profile ({@code features.moneyLock} and
 * {@code moneyLock.unlockWaitHours}).
 *
 * @param enabled         the {@code moneyLock} feature flag; off answers 404 FEATURE_NOT_ENABLED and runs no release job
 * @param unlockWait      the wait between a proved unlock request and the release; default 48 hours, our choice and not a MAS rule
 * @param unlockAction    the iam step-up action an unlock spends; its binding is lockId, accountId, currency and amountMinor
 * @param initialDelay    wait after start-up before the first release and PLACING-sweep run
 * @param releaseInterval how often the release job looks for locks whose wait has elapsed
 * @param releaseBatch    most locks one run claims
 * @param releaseLease    how long one replica owns a lock it claimed before another replica may claim it
 * @param placingStaleAfter how long a lock may stay PLACING (the core did not answer) before the sweeper looks for its lien at the core
 */
@Validated
@ConfigurationProperties("payments.money-lock")
public record MoneyLockProperties(@DefaultValue("false") boolean enabled,
                                  @NotNull @DefaultValue("PT48H") Duration unlockWait,
                                  @NotBlank @DefaultValue("MONEY_LOCK_UNLOCK") String unlockAction,
                                  @NotNull @DefaultValue("PT30S") Duration initialDelay,
                                  @NotNull @DefaultValue("PT10S") Duration releaseInterval,
                                  @Min(1) @Max(500) @DefaultValue("20") int releaseBatch,
                                  @NotNull @DefaultValue("PT2M") Duration releaseLease,
                                  @NotNull @DefaultValue("PT5M") Duration placingStaleAfter) {

    public MoneyLockProperties {
        if (unlockWait.isNegative() || unlockWait.isZero()) {
            throw new IllegalArgumentException("payments.money-lock.unlock-wait must be positive");
        }
    }
}
