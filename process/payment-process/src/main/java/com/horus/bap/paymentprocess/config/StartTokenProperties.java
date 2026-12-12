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
 * @param retentionSkew how long past its expiry the single-use mark of a token is kept, to cover clock skew between the services; must be at least 120 s, above the 60 s skew Spring's token validator allows
 */
@Validated
@ConfigurationProperties("payment-process.start-token")
public record StartTokenProperties(@NotEmpty @DefaultValue("payments-bff-svc") List<String> allowedAzp,
                                   @NotNull @DefaultValue("PT120S") Duration maxLifetime,
                                   @NotNull @DefaultValue("PT120S") Duration retentionSkew) {

    /** Spring's token validator accepts a token up to this long after its expiry. */
    static final Duration VALIDATOR_SKEW = Duration.ofSeconds(60);
    static final Duration MIN_RETENTION_SKEW = VALIDATOR_SKEW.multipliedBy(2);

    public StartTokenProperties {
        if (retentionSkew != null && retentionSkew.compareTo(MIN_RETENTION_SKEW) < 0) {
            throw new IllegalArgumentException("payment-process.start-token.retention-skew must be at least " + MIN_RETENTION_SKEW
                    + ", above the " + VALIDATOR_SKEW + " validator skew, so a used token's mark outlives the token");
        }
    }
}
