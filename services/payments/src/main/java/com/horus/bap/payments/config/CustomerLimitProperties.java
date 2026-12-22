package com.horus.bap.payments.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Customer-set lower limits (#300, D-104). {@code enabled} and {@code raiseWait} mirror the bank profile.
 *
 * @param enabled       feature flag; off answers 404 FEATURE_NOT_ENABLED and runs no apply job
 * @param limitTypes    the payment types (the {@code limitType} of the limit rule set) a customer can set a limit for
 * @param currency      the currency of customer limits; a limit in another currency is a 422
 * @param raiseWait     the wait between a confirmed raise and the day it counts; default 24 hours, our choice and not a regulated figure
 * @param raiseAction   the iam step-up action a raise spends; its binding is limitType, currency and amountMinor of the requested limit
 * @param initialDelay  wait after start-up before the first apply run
 * @param applyInterval how often the job looks for raises whose wait has elapsed
 * @param applyBatch    most raises one run applies
 */
@Validated
@ConfigurationProperties("payments.customer-limits")
public record CustomerLimitProperties(@DefaultValue("false") boolean enabled,
                                      @NotEmpty @DefaultValue({"SG_P2P", "SG_FAMILY_ALLOWANCE", "SG_FAST", "BILL_PAYMENT"}) List<@NotBlank String> limitTypes,
                                      @NotBlank @Pattern(regexp = "[A-Z]{3}") @DefaultValue("SGD") String currency,
                                      @NotNull @DefaultValue("PT24H") Duration raiseWait,
                                      @NotBlank @DefaultValue("CUSTOMER_LIMIT_RAISE") String raiseAction,
                                      @NotNull @DefaultValue("PT30S") Duration initialDelay,
                                      @NotNull @DefaultValue("PT1M") Duration applyInterval,
                                      @Min(1) @Max(500) @DefaultValue("50") int applyBatch) {

    public CustomerLimitProperties {
        if (raiseWait.isNegative() || raiseWait.isZero()) {
            throw new IllegalArgumentException("payments.customer-limits.raise-wait must be positive");
        }
    }
}
