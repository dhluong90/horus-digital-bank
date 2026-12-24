package com.horus.bap.payments.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Payments held for a check (D-148).
 *
 * @param expiryHours hours a payment is held before nobody can decide it any more; {@code screeningHold.expiryHours} of the bank profile, the
 *                    same value payment-process uses. A change applies to payments held after it.
 */
@Validated
@ConfigurationProperties("payments.held-payment")
public record HeldPaymentProperties(@DefaultValue("24") @Min(1) @Max(720) int expiryHours) {
}
