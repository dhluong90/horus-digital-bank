package com.horus.bap.paymentprocess.adapter.out.process;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Per-stage toggles for optional {@code payment-order} subprocesses. The hub submission
 * ({@code pay-hub-submit-v1}) always runs.
 *
 * @param eligibilityEnabled whether {@code pay-eligibility-v1} runs (defaults to {@code true})
 * @param validationEnabled  whether {@code pay-account-validation-v1} runs (defaults to {@code true})
 * @param notifyEnabled      whether {@code pay-notify-v1} runs (defaults to {@code true})
 */
@ConfigurationProperties("payment-process.stages")
public record StageToggleProperties(@DefaultValue("true") boolean eligibilityEnabled,
                                    @DefaultValue("true") boolean validationEnabled,
                                    @DefaultValue("true") boolean notifyEnabled) {

    public static StageToggleProperties defaults() {
        return new StageToggleProperties(true, true, true);
    }
}
