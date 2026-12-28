package com.horus.bap.commons.web;

import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/**
 * Runs a write once per Idempotency-Key (AP-08). The effect and the stored result commit in one transaction. When the
 * effect fails the claim is freed, so the caller can retry the same key.
 */
public final class IdempotentExecutor {

    /** The status to answer with, the body, and whether it is a stored answer. */
    public record Result<T>(int status, T body, boolean replay) {
    }

    private final Idempotency store;
    private final TransactionTemplate tx;
    private final ObjectMapper json;

    public IdempotentExecutor(Idempotency store, TransactionTemplate tx, ObjectMapper json) {
        this.store = store;
        this.tx = tx;
        this.json = json;
    }

    /**
     * @param requestText canonical text of the request (operation target and body) used to detect key reuse
     * @param successStatus status of the first answer; a replay answers 200
     */
    public <T> Result<T> execute(String tenantId, String operation, String key, String requestText, int successStatus,
                                 Class<T> type, Supplier<T> effect) {
        return execute(tenantId, operation, key, requestText, successStatus, type, () -> null, nothing -> effect.get());
    }

    /**
     * The same with reads of other services first: {@code prepare} runs after the claim and before the transaction opens, so a slow answer
     * holds no database connection. A replay runs neither; when either fails the claim is freed.
     */
    public <P, T> Result<T> execute(String tenantId, String operation, String key, String requestText, int successStatus,
                                    Class<T> type, Supplier<P> prepare, Function<P, T> effect) {
        Idempotency.Claim claim = store.claim(tenantId, operation, key, Idempotency.hash(requestText));
        if (claim.replay()) {
            return new Result<>(200, json.readValue(claim.body(), type), true);
        }
        try {
            P prepared = prepare.get();
            T body = tx.execute(status -> {
                T value = effect.apply(prepared);
                store.complete(tenantId, operation, key, successStatus, json.writeValueAsString(value));
                return value;
            });
            return new Result<>(successStatus, body, false);
        } catch (RuntimeException e) {
            store.abandon(tenantId, operation, key);
            throw e;
        }
    }
}
