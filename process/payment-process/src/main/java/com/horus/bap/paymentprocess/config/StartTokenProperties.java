package com.horus.bap.paymentprocess.config;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * The start call accepts only a token the BFF exchanged for the customer's (RFC 8693, ADR-0011).
 *
 * @param allowedAzp    clients that may hold such a token ({@code azp}); the exchange is made by the payments BFF
 * @param maxLifetime   the longest {@code exp - iat} accepted; Keycloak issues 60 s, so this is a ceiling against a misconfigured realm
 * @param retentionSkew how long past its expiry the single-use mark of a token is kept, to cover clock skew between the services
 */
@Validated
@ConfigurationProperties("payment-process.start-token")
public record StartTokenProperties(@NotEmpty @DefaultValue("payments-bff-svc") List<String> allowedAzp,
                                   @NotNull @DefaultValue("PT120S") Duration maxLifetime,
                                   @NotNull @DefaultValue("PT60S") Duration retentionSkew) {
}
