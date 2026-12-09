package com.horus.bap.paymenthubacl.config;

import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * {@code acl.paymentHub} of the bank profile (D-079): which service and which backend speak to the bank's hub.
 *
 * @param service         the ACL service name, {@code payment-hub-acl}
 * @param backend         the backend: {@code simulated} (MVP); later one per hub family, for example {@code aci}
 * @param validUntilGrace clock-skew grace on {@code validUntil} before a {@code NOT_FOUND} can be final (D-083, default 60 s)
 * @param pollInterval    how often open orders are polled when the backend does not push statuses
 * @param pollBatch       open orders polled per round
 */
@Validated
@ConfigurationProperties("acl.payment-hub")
public record PaymentHubAclProperties(@NotBlank String service, @NotBlank String backend, Duration validUntilGrace,
                                      Duration pollInterval, Integer pollBatch) {

    public PaymentHubAclProperties {
        validUntilGrace = validUntilGrace == null ? Duration.ofSeconds(60) : validUntilGrace;
        pollInterval = pollInterval == null ? Duration.ofSeconds(2) : pollInterval;
        pollBatch = pollBatch == null ? 100 : pollBatch;
    }
}
