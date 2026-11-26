package com.horus.bap.paymentsbff.config;

import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * @param url         base URL of payment-process
 * @param readTimeout how long to wait for payment-process; it answers 202 after recording the command, so this stays short
 */
@Validated
@ConfigurationProperties("payments-bff.process")
public record ProcessProperties(@NotBlank String url, @DefaultValue("5s") Duration readTimeout) {
}
