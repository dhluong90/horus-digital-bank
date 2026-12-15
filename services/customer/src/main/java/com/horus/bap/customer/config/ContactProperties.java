package com.horus.bap.customer.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * What the contact read tells a channel about the customer's mobile number and the bank that calls (#304, screen 25).
 *
 * @param bankName      the bank's display name in the call-back line ("Call from Harbour Bank"); our own tenant name, set per deployment
 * @param visiblePrefix leading characters of the number shown as stored, normally "+" and the country code ("+65")
 * @param visibleSuffix trailing digits shown; the digits between are hidden. A number too short to hide anything is hidden completely
 */
@Validated
@ConfigurationProperties("customer.contact")
public record ContactProperties(@DefaultValue("Harbour Bank") @NotBlank String bankName,
                                @DefaultValue("3") @Min(0) @Max(5) int visiblePrefix,
                                @DefaultValue("4") @Min(0) @Max(6) int visibleSuffix) {
}
