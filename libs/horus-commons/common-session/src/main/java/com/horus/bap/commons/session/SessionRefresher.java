package com.horus.bap.commons.session;

import java.util.Optional;

/**
 * Renews the tokens of a session that is near expiry. Only the service that owns the session writes it (customer-bff); a
 * service that only reads sessions has no refresher and uses the stored token as it is.
 */
@FunctionalInterface
public interface SessionRefresher {

    /** @return the session with fresh tokens, already saved; empty when the refresh was refused (the session is then over) */
    Optional<Session> refresh(String sessionId, Session session);
}
