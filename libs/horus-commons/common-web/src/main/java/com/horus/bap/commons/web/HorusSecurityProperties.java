package com.horus.bap.commons.web;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Resource-server settings shared by the services. The identity provider is Keycloak (realm horus-bank); a service
 * validates the token again even when the edge did (T-03).
 *
 * @param enabled  turn the resource server off only in local experiments; tests provide their own JwtDecoder
 * @param jwksUri  where the signing keys are fetched (the internal address of the identity provider)
 * @param issuer   the expected token issuer (the public address the browser sees); empty skips the issuer check
 */
@ConfigurationProperties("horus.security")
public record HorusSecurityProperties(boolean enabled, String jwksUri, String issuer) {

    public HorusSecurityProperties {
        // enabled defaults to true when the property is absent
    }
}
