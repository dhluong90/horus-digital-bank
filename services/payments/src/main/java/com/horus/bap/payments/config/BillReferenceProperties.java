package com.horus.bap.payments.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * How a customer's bill reference is kept (#310). The reference can be a card number, so it is sealed, never stored in clear.
 *
 * @param key the secret the sealing and blind-index keys come from, at least 32 characters; set it from the environment or a vault,
 *            and the service refuses to start without it
 */
@Validated
@ConfigurationProperties("payments.bill-reference")
public record BillReferenceProperties(@NotBlank @Size(min = 32) String key) {
}
