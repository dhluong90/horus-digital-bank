package com.horus.bap.paymentprocess.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Where the binding keys of an overseas creditor are mounted (ADR-0014). The file comes from the secret store (a mounted Kubernetes
 * Secret); the keys are never in configuration, code or an image. With no file, an overseas payment is refused with 503 and nothing
 * is started; every other payment type is unaffected.
 *
 * @param keysFile path of the properties file holding {@code active.<tenant>=<kid>} and {@code key.<tenant>.<kid>=<base64, 32 bytes or more>};
 *                 env {@code PROCESS_CREDITOR_KEYS_FILE}
 */
@ConfigurationProperties("payment-process.creditor-binding")
public record CreditorBindingProperties(String keysFile) {
}
