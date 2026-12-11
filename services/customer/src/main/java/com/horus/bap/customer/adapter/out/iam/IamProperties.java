package com.horus.bap.customer.adapter.out.iam;

import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * iam, where the customer's step-up is spent when a payee changes (ADR-0010). Called with this service's own token
 * (scopes svc:iam.step-up.consume and svc:on-behalf); the customer goes in X-Customer-Id.
 *
 * @param url            base URL of iam
 * @param connectTimeout connect timeout; iam unreachable means no payee changes (fail closed)
 * @param readTimeout    read timeout
 * @param tokenUri       token endpoint of the identity provider
 * @param clientId       this service's client id
 * @param clientSecret   this service's client secret; set it from the environment, never in a file
 */
@Validated
@ConfigurationProperties("customer.iam")
public record IamProperties(@NotBlank @DefaultValue("http://localhost:8087") String url,
                            @DefaultValue("2s") Duration connectTimeout,
                            @DefaultValue("3s") Duration readTimeout,
                            @DefaultValue("") String tokenUri,
                            @DefaultValue("customer-svc") String clientId,
                            @DefaultValue("") String clientSecret) {
}
