package com.horus.bap.payments.config;

import jakarta.validation.constraints.NotBlank;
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
 * @param ruleId       the rule of the pay-screening set that allows the exemption; written to the audit row. payments decides it, never the caller
 * @param ownAccountProducts the product allow-list written to the audit row. payment-process decides the exemption with its own copy
 *                           ({@code payment-process.screening.own-account-products}); the services deploy independently and neither has an API
 *                           for the other's list, so keep the two equal
 */
@Validated
@ConfigurationProperties("payments.screening-exemption")
public record ScreeningExemptionProperties(@DefaultValue({"OWN_TRANSFER", "INTERNAL_TRANSFER"}) @NotEmpty Set<String> paymentTypes,
                                          @DefaultValue("SCR-OWN-ACCOUNT-EXEMPT") @NotBlank String ruleId,
                                          @DefaultValue({"EVERYDAY", "SAVINGS"}) @NotEmpty Set<String> ownAccountProducts) {
}
