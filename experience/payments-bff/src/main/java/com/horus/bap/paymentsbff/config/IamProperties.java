package com.horus.bap.paymentsbff.config;

import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * The iam service, for customer step-up (#372). Called with the same service token as payment-process.
 *
 * @param url         base URL of iam
 * @param readTimeout how long to wait for iam; a challenge and a verify are short database writes
 */
@Validated
@ConfigurationProperties("payments-bff.iam")
public record IamProperties(@NotBlank String url, @DefaultValue("3s") Duration readTimeout) {
}
