package com.horus.bap.paymentsbff.config;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Where the BFF reads the customer's current device from. It is a claim of the verified token and never a header the app sends, so a
 * customer cannot name an older device to avoid the cooling-off of a new one (D-139). Without the claim no device is sent and payments
 * applies no cooling-off.
 *
 * @param claim name of the access token claim that carries the device id
 */
@Validated
@ConfigurationProperties("payments-bff.device")
public record DeviceProperties(@NotBlank @DefaultValue("device_id") String claim) {
}
