package com.horus.bap.commons.web;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

/**
 * Keeps the real reason a token failed in the server log and gives the caller one generic text (#132). A bad token stays a
 * {@link BadJwtException} (401); an outage of the key set is a plain {@link JwtException} (503).
 */
public final class GenericErrorJwtDecoder implements JwtDecoder {

    private static final Log LOG = LogFactory.getLog(GenericErrorJwtDecoder.class);

    /** The only text for an identity provider outage. */
    public static final String UNAVAILABLE_DESCRIPTION = "The token could not be checked.";

    private final JwtDecoder delegate;

    public GenericErrorJwtDecoder(JwtDecoder delegate) {
        this.delegate = delegate;
    }

    @Override
    public Jwt decode(String token) throws JwtException {
        try {
            return delegate.decode(token);
        } catch (BadJwtException e) {
            LOG.warn("Token refused: " + LogSafe.clean(e.getMessage()));
            throw new BadJwtException(TokenValidators.GENERIC_DESCRIPTION);
        } catch (JwtException e) {
            // Not a bad token: the key set could not be fetched. Spring Security turns this into an authentication service error,
            // which the entry point answers with 503 (TokenAuthenticationEntryPoint).
            LOG.error("Token could not be checked: " + LogSafe.clean(e.getMessage()));
            throw new JwtException(UNAVAILABLE_DESCRIPTION);
        }
    }
}
