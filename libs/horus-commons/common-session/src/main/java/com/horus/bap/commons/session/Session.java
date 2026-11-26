package com.horus.bap.commons.session;

import java.time.Instant;

/**
 * What a signed-in browser session holds in Redis. The tokens never leave the server: the browser has only the opaque
 * session id in an HttpOnly cookie.
 */
public record Session(String tenantId, String customerId, String displayName, String accessToken, String refreshToken,
                      Instant accessExpiresAt) {

    public boolean accessTokenExpiresWithin(java.time.Duration margin, Instant now) {
        return accessExpiresAt == null || !accessExpiresAt.isAfter(now.plus(margin));
    }

    public Session withTokens(String accessToken, String refreshToken, Instant accessExpiresAt) {
        return new Session(tenantId, customerId, displayName, accessToken, refreshToken, accessExpiresAt);
    }
}
