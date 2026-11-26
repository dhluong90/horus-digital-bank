package com.horus.bap.customerbff.adapter.out.identity;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param tokenUri     the realm's token endpoint, as reachable from this service
 * @param clientId     the confidential client allowed to use the password grant
 * @param clientSecret its secret; set it from the environment, never in a file
 */
@Validated
@ConfigurationProperties("customer-bff.keycloak")
public record KeycloakProperties(@NotBlank String tokenUri, @NotBlank String clientId, @NotBlank String clientSecret) {
}
