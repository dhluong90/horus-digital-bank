package com.horus.bap.payments.config;

import jakarta.validation.constraints.NotEmpty;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Screening exemption audit (D-110).
 *
 * @param paymentTypes payment types whose credit goes only to the order's creditor account, so an own-account exemption may be recorded
 *                     for them; an order of any other type is refused
 */
@Validated
@ConfigurationProperties("payments.screening-exemption")
public record ScreeningExemptionProperties(@DefaultValue({"OWN_TRANSFER", "INTERNAL_TRANSFER"}) @NotEmpty Set<String> paymentTypes) {
}
