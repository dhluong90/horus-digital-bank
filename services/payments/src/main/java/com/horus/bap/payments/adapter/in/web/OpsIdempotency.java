package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.web.IdempotentExecutor.Result;
import com.horus.bap.commons.web.Idempotency;
import java.util.function.Supplier;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.ObjectMapper;

/**
 * Idempotent on the key for an effect that asks the hub: the claim is its own short transaction, the effect keeps its own transactions, and the
 * result is stored once the effect is done, so no HTTP call runs inside a database transaction. A failed effect frees the key for a retry.
 */
public final class OpsIdempotency {

    private final Idempotency idempotency;
    private final ObjectMapper json;

    public OpsIdempotency(Idempotency idempotency, ObjectMapper json) {
        this.idempotency = idempotency;
        this.json = json;
    }

    public <T> ResponseEntity<T> outside(String tenant, String operation, String key, String text, int status, Class<T> type, Supplier<T> effect) {
        Idempotency.Claim claim = idempotency.claim(tenant, operation, key, Idempotency.hash(text));
        if (claim.replay()) {
            return answer(new Result<>(claim.status() == 0 ? status : claim.status(), json.readValue(claim.body(), type), true));
        }
        T body;
        try {
            body = effect.get();
        } catch (RuntimeException e) {
            idempotency.abandon(tenant, operation, key);
            throw e;
        }
        idempotency.complete(tenant, operation, key, status, json.writeValueAsString(body));
        return answer(new Result<>(status, body, false));
    }

    public static <T> ResponseEntity<T> answer(Result<T> result) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(result.status());
        if (result.replay()) {
            builder.header("Idempotency-Replayed", "true");
        }
        return builder.body(result.body());
    }
}
