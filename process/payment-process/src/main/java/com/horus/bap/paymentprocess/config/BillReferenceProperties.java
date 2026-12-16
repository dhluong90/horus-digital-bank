package com.horus.bap.paymentprocess.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * How the customer's bill reference is kept in the case (#310). It can be a card number, so it is sealed while the case is open and
 * deleted when the case ends.
 *
 * @param key the secret the sealing key comes from, at least 32 characters; set it from the environment or a vault, and the
 *            service refuses to start without it
 */
@Validated
@ConfigurationProperties("payment-process.bill-reference")
public record BillReferenceProperties(@NotBlank @Size(min = 32) String key) {
}
