package com.horus.bap.paymenthubacl.adapter.out.persistence;

import com.horus.bap.commons.web.Idempotency;
import com.horus.bap.paymenthubacl.application.port.out.AnswerStore;
import java.util.Optional;
import tools.jackson.databind.ObjectMapper;

/** {@link AnswerStore} on the shared {@link Idempotency} protocol, answers kept as JSON in {@code pha_idempotency}. */
public final class JdbcAnswerStore implements AnswerStore {

    private final Idempotency store;
    private final ObjectMapper json;

    public JdbcAnswerStore(Idempotency store, ObjectMapper json) {
        this.store = store;
        this.json = json;
    }

    @Override
    public <T> Optional<Stored<T>> claim(String tenantId, String operation, String key, String requestHash, Class<T> type) {
        Idempotency.Claim claim = store.claim(tenantId, operation, key, requestHash);
        if (!claim.replay()) {
            return Optional.empty();
        }
        return Optional.of(new Stored<>(claim.status(), json.readValue(claim.body(), type)));
    }

    @Override
    public void complete(String tenantId, String operation, String key, int status, Object answer) {
        store.complete(tenantId, operation, key, status, json.writeValueAsString(answer));
    }

    @Override
    public void abandon(String tenantId, String operation, String key) {
        store.abandon(tenantId, operation, key);
    }
}
