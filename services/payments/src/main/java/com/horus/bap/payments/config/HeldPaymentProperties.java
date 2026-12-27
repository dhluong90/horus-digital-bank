package com.horus.bap.payments.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Payments held for a check (#674, D-146).
 *
 * @param expiryHours hours from the hold to its end, 1 to 720; {@code heldPayment.expiryHours} of the bank profile. The end is fixed when
 *                    the hold begins, so a change applies to payments held after it. payment-process reads the end from the order.
 */
@Validated
@ConfigurationProperties("payments.held-payment")
public record HeldPaymentProperties(@DefaultValue("24") @Min(1) @Max(720) int expiryHours) {
}
