package com.horus.bap.commons.web;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

/** Keeps the real reason a token failed in the server log and gives the caller one generic text (#132). */
public final class GenericErrorJwtDecoder implements JwtDecoder {

    private static final Log LOG = LogFactory.getLog(GenericErrorJwtDecoder.class);

    private final JwtDecoder delegate;

    public GenericErrorJwtDecoder(JwtDecoder delegate) {
        this.delegate = delegate;
    }

    @Override
    public Jwt decode(String token) throws JwtException {
        try {
            return delegate.decode(token);
        } catch (JwtException e) {
            LOG.warn("Token refused: " + e.getMessage());
            throw new BadJwtException(TokenValidators.GENERIC_DESCRIPTION);
        }
    }
}
