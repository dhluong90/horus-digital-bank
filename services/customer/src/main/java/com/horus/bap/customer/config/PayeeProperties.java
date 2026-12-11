package com.horus.bap.customer.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Limits on a customer's saved payees.
 *
 * @param maxPerCustomer most payees one customer may keep; a further add answers 409 PAYEE_LIMIT_REACHED
 * @param maxNameLength  longest payee name in characters
 */
@Validated
@ConfigurationProperties("customer.payees")
public record PayeeProperties(@DefaultValue("50") @Min(1) @Max(1000) int maxPerCustomer,
                              @DefaultValue("60") @Min(1) @Max(140) int maxNameLength) {
}
