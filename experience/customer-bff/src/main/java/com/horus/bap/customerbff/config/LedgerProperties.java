package com.horus.bap.customerbff.config;

import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * @param url         base URL of the ledger service
 * @param tokenUri    OIDC token endpoint for this service's client-credentials sign-in; blank turns it off (tests)
 * @param clientId    the service client of customer-bff, holding svc:ledger.read and svc:on-behalf
 * @param clientSecret the client secret; set it from the environment, never in a file
 * @param readTimeout how long to wait for the ledger, which waits for the bank core
 */
@Validated
@ConfigurationProperties("customer-bff.ledger")
public record LedgerProperties(@NotBlank String url, String tokenUri, @DefaultValue("customer-bff-svc") String clientId,
                               String clientSecret, @DefaultValue("8s") Duration readTimeout) {
}
