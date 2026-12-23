package com.horus.bap.commons.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import tools.jackson.databind.json.JsonMapper;

/** Follow-up of #132: an outage of the identity provider answers 503, a bad token 401, both with fixed texts. */
class TokenAuthenticationEntryPointTest {

    private final TokenAuthenticationEntryPoint entryPoint = new TokenAuthenticationEntryPoint(JsonMapper.builder().build());

    @Test
    void aBadTokenAnswers401WithTheGenericText() throws Exception {
        var res = new MockHttpServletResponse();
        entryPoint.commence(new MockHttpServletRequest("GET", "/x"), res, new InvalidBearerTokenException("Jwt expired at 2026-01-01"));
        assertEquals(401, res.getStatus());
        assertTrue(res.getContentAsString().contains("UNAUTHENTICATED"));
        assertFalse(res.getContentAsString().contains("expired"));
    }

    @Test
    void anIdentityOutageAnswers503WithAFixedText() throws Exception {
        var res = new MockHttpServletResponse();
        entryPoint.commence(new MockHttpServletRequest("GET", "/x"), res,
                new AuthenticationServiceException("Couldn't retrieve remote JWK set: Connection refused"));
        assertEquals(503, res.getStatus());
        assertTrue(res.getContentAsString().contains("IDENTITY_UNAVAILABLE"));
        assertFalse(res.getContentAsString().contains("JWK"));
    }
}
