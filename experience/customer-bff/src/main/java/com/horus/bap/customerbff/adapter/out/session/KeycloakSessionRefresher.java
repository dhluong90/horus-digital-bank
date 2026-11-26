package com.horus.bap.customerbff.adapter.out.session;

import com.horus.bap.commons.session.Session;
import com.horus.bap.commons.session.SessionRefresher;
import com.horus.bap.commons.session.SessionStore;
import com.horus.bap.customerbff.application.port.out.IdentityProvider;
import com.horus.bap.customerbff.application.port.out.IdentityProvider.InvalidCredentialsException;
import java.util.Optional;

/** Swaps the stored refresh token for new tokens at the identity provider and saves them in the same session. */
public class KeycloakSessionRefresher implements SessionRefresher {

    private final IdentityProvider identity;
    private final SessionStore store;

    public KeycloakSessionRefresher(IdentityProvider identity, SessionStore store) {
        this.identity = identity;
        this.store = store;
    }

    @Override
    public Optional<Session> refresh(String sessionId, Session session) {
        try {
            var t = identity.refresh(session.refreshToken());
            if (!t.customer().customerId().equals(session.customerId()) || !t.customer().tenantId().equals(session.tenantId())) {
                return Optional.empty();
            }
            Session renewed = session.withTokens(t.accessToken(), t.refreshToken(), t.accessExpiresAt());
            store.save(sessionId, renewed);
            return Optional.of(renewed);
        } catch (InvalidCredentialsException e) {
            return Optional.empty();
        }
    }
}
