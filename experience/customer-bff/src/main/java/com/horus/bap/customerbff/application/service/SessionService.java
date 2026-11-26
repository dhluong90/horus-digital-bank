package com.horus.bap.customerbff.application.service;

import com.horus.bap.customerbff.application.port.in.SessionUseCase;
import com.horus.bap.customerbff.application.port.out.IdentityProvider;
import com.horus.bap.customerbff.application.port.out.IdentityProvider.Tokens;
import com.horus.bap.customerbff.application.port.out.SessionPort;

public class SessionService implements SessionUseCase {

    private final IdentityProvider identity;
    private final SessionPort sessions;

    public SessionService(IdentityProvider identity, SessionPort sessions) {
        this.identity = identity;
        this.sessions = sessions;
    }

    @Override
    public SignedIn signIn(String username, String password) {
        Tokens tokens = identity.authenticate(username, password);
        return new SignedIn(sessions.open(tokens), tokens.customer().displayName());
    }

    @Override
    public void signOut(String sessionId) {
        sessions.close(sessionId);
    }
}
