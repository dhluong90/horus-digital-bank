package com.horus.bap.paymentprocess.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * The new-device cooling-off (#302, D-103, D-104). Mirrors the bank profile: {@code enabled} is {@code features.coolingOff},
 * {@code coolingOffHours} is {@code newDevice.coolingOffHours} and {@code maxTotalMinor} is {@code newDevice.maxTotalSgd}.
 *
 * @param enabled         the {@code coolingOff} feature; off runs no check and calls no iam
 * @param coolingOffHours hours after a device is bound that payments are restricted; 12 is the SRF floor for a token activation, a bank may set more, never less
 * @param maxTotalMinor   most the customer may pay in total during it, in minor units of {@code currency}; 20000 is SGD 200.00 (our choice, MAS sets no figure)
 * @param currency        currency of the total
 * @param deviceClaim     claim of the verified start token that names the device the customer is using
 * @param iamUrl          base URL of iam, which holds the device bindings
 */
@Validated
@ConfigurationProperties("payment-process.new-device")
public record NewDeviceProperties(@DefaultValue("false") boolean enabled,
                                  @Min(value = 12, message = "below the 12 hour SRF floor") @DefaultValue("12") int coolingOffHours,
                                  @Min(0) @DefaultValue("20000") long maxTotalMinor,
                                  @Pattern(regexp = "[A-Z]{3}") @DefaultValue("SGD") String currency,
                                  @NotBlank @DefaultValue("device_id") String deviceClaim,
                                  @NotBlank @DefaultValue("http://localhost:8087") String iamUrl) {
}
