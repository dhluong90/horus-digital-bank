package com.horus.bap.commons.web;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Resource-server settings shared by the services. The identity provider is Keycloak (realm horus-bank); a service
 * validates the token again even when the edge did (T-03).
 *
 * @param enabled  turn the resource server off only in local experiments; tests provide their own JwtDecoder
 * @param jwksUri  where the signing keys are fetched (the internal address of the identity provider)
 * @param issuer   the expected token issuer (the public address the browser sees); empty skips the issuer check
 * @param audience the audience this service requires in the token ({@code aud}); required when the resource server is on; a blank value stops the start (#130). A customer token
 *                 carries the BFF audiences only, so a service that sets this refuses it (#48)
 * @param allowedClients the client ids ({@code azp}) that may call this service; required, a blank list stops the start (#130)
 */
@ConfigurationProperties("horus.security")
public record HorusSecurityProperties(boolean enabled, String jwksUri, String issuer, String audience, List<String> allowedClients) {

    public HorusSecurityProperties {
        allowedClients = allowedClients == null ? List.of() : List.copyOf(allowedClients);
    }
}
