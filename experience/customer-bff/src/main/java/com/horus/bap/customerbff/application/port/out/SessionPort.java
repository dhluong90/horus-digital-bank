package com.horus.bap.customerbff.application.port.out;

import com.horus.bap.customerbff.application.port.out.IdentityProvider.Tokens;

/** The session store (Redis). customer-bff is its only writer. */
public interface SessionPort {

    /** @return the new session id */
    String open(Tokens tokens);

    void close(String sessionId);
}
