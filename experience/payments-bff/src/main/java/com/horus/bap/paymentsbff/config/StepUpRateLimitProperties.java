package com.horus.bap.paymentsbff.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * How often one customer may send a step-up token to {@code POST /v1/payments/{id}/step-up}. A token iam refuses leaves the
 * order waiting, so without a limit a stolen session could pass tokens in bulk. The count is kept per service instance.
 *
 * @param maxRequests requests one customer may make in the window, over all payments
 * @param window      length of the sliding window
 */
@Validated
@ConfigurationProperties("payments-bff.step-up-rate-limit")
public record StepUpRateLimitProperties(@Min(1) @DefaultValue("5") int maxRequests,
                                        @NotNull @DurationMin(seconds = 1) @DefaultValue("PT1M") Duration window) {
}
