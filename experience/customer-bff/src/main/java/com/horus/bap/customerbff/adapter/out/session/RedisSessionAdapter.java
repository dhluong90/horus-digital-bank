package com.horus.bap.customerbff.adapter.out.session;

import com.horus.bap.commons.session.Session;
import com.horus.bap.commons.session.SessionStore;
import com.horus.bap.customerbff.application.port.out.IdentityProvider.Tokens;
import com.horus.bap.customerbff.application.port.out.SessionPort;

public class RedisSessionAdapter implements SessionPort {

    private final SessionStore store;

    public RedisSessionAdapter(SessionStore store) {
        this.store = store;
    }

    @Override
    public String open(Tokens t) {
        String id = SessionStore.newId();
        store.save(id, new Session(t.customer().tenantId(), t.customer().customerId(), t.customer().displayName(), t.accessToken(),
                t.refreshToken(), t.accessExpiresAt()));
        return id;
    }

    @Override
    public void close(String sessionId) {
        store.delete(sessionId);
    }
}
