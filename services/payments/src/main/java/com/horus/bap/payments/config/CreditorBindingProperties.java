package com.horus.bap.payments.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Where the binding keys of an overseas creditor are mounted (ADR-0014). The file comes from the secret store (a mounted Kubernetes
 * Secret) and holds the same keys as payment-process; the keys are never in configuration, code or an image. With no file, an overseas
 * order is refused with 503 and nothing is stored.
 *
 * @param keysFile path of the properties file holding {@code active.<tenant>=<kid>} and {@code key.<tenant>.<kid>=<base64, 32 bytes or more>};
 *                 env {@code PAYMENTS_CREDITOR_KEYS_FILE}
 */
@ConfigurationProperties("payments.creditor-binding")
public record CreditorBindingProperties(String keysFile) {
}
