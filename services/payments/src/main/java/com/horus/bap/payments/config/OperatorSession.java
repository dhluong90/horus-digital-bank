package com.horus.bap.payments.config;

import java.util.Collection;
import java.util.Map;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * The operator-session rule of the operator API (D-101, #305). Only a person who signed in as an operator passes. A customer
 * token, the token the BFF exchanged for a customer, and a service token are refused with 403 whatever scopes they hold:
 * the token must name no customer, come from an operator client, carry the operator role and belong to a person, not a
 * service account.
 */
public class OperatorSession {

    private final OperatorProperties props;

    public OperatorSession(OperatorProperties props) {
        this.props = props;
    }

    /** Used from {@code @PreAuthorize("@operatorSession.allows(authentication)")}. */
    public boolean allows(Authentication authentication) {
        if (!(authentication instanceof JwtAuthenticationToken token) || !authentication.isAuthenticated()) {
            return false;
        }
        Jwt jwt = token.getToken();
        if (jwt.getClaimAsString("customer_id") != null) {
            return false;
        }
        String user = jwt.getClaimAsString("preferred_username");
        if (user != null && user.startsWith("service-account-")) {
            return false;
        }
        String azp = jwt.getClaimAsString("azp");
        if (azp == null || !props.clients().contains(azp)) {
            return false;
        }
        return jwt.getSubject() != null && !jwt.getSubject().isBlank() && roles(jwt).contains(props.role());
    }

    private static Collection<?> roles(Jwt jwt) {
        Object realm = jwt.getClaim("realm_access");
        if (realm instanceof Map<?, ?> m && m.get("roles") instanceof Collection<?> roles) {
            return roles;
        }
        return java.util.List.of();
    }
}
