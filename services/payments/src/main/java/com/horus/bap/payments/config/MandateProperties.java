package com.horus.bap.payments.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * GIRO direct debits (#313, #314). The step-up actions must be in iam's {@code horus.iam.step-up.actions}.
 *
 * @param approveAction    the iam step-up action an approval spends; its binding is mandateId, currency and amountMinor (the approved limit)
 * @param raiseLimitAction the iam step-up action a limit raise spends; its binding is mandateId, currency and amountMinor (the new limit)
 * @param cancelAction     the iam step-up action a cancel spends; its binding is mandateId
 * @param recentDebits     how many of the latest debits are shown under each mandate
 */
@Validated
@ConfigurationProperties("payments.mandates")
public record MandateProperties(@NotBlank @DefaultValue("MANDATE_APPROVE") String approveAction,
                                @NotBlank @DefaultValue("MANDATE_LIMIT_RAISE") String raiseLimitAction,
                                @NotBlank @DefaultValue("MANDATE_CANCEL") String cancelAction,
                                @Min(1) @Max(10) @DefaultValue("3") int recentDebits) {
}
