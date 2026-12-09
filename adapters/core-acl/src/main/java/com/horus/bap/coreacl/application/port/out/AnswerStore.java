package com.horus.bap.coreacl.application.port.out;

import java.util.Optional;

/**
 * Idempotency store for write answers (AP-08). {@link #claim} returns the stored answer (replay), empty for a fresh
 * claim, or fails with {@code IDEMPOTENCY_KEY_REUSE_MISMATCH} (422) or {@code IDEMPOTENCY_IN_FLIGHT} (409).
 */
public interface AnswerStore {

    <T> Optional<Stored<T>> claim(String tenantId, String operation, String key, String requestHash, Class<T> type);

    void complete(String tenantId, String operation, String key, int status, Object answer);

    void abandon(String tenantId, String operation, String key);

    record Stored<T>(int status, T answer) {
    }
}
