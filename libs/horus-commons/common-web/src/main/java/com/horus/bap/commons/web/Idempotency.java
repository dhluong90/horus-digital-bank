package com.horus.bap.commons.web;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Idempotency store for a service's own database (AP-08). One table per service, key {@code (tenant_id, operation, idem_key)}.
 *
 * <p>The protocol has three calls. {@link #claim} runs in its own short transaction and either returns a stored result
 * (replay), a fresh claim, or fails with {@code IDEMPOTENCY_KEY_REUSE_MISMATCH} (422) or {@code IDEMPOTENCY_IN_FLIGHT} (409).
 * {@link #complete} stores the result and must run in the same transaction as the effect. {@link #abandon} frees the key
 * when the effect failed in a way the caller may retry, such as a core that was down. A claim that was never completed
 * can be taken over after {@link #STALE_AFTER_SECONDS} seconds, so a crashed request does not block the key forever.
 *
 * <p>A key keeps its owner until the end. Each claim carries the time it was taken ({@code claimed_at}, which a takeover
 * renews), and the request that took it keeps that value on its own thread. {@link #complete} and {@link #abandon} change
 * only the claim they still own. A request that lost its claim to a takeover gets {@code IDEMPOTENCY_IN_FLIGHT} (409) from
 * {@link #complete}. Where the answer is stored in the effect's transaction (the shared {@link IdempotentExecutor}), that
 * transaction rolls back with it. Where the effect ran outside a transaction and the answer is stored afterwards, the effect
 * stays and the caller gets the 409. The loser leaves the new owner's claim alone. Claim, effect and complete of one request
 * run on one thread, as every caller does; a thread without a mark can neither complete nor free a claim.
 *
 * <p>Table columns: tenant_id, operation, idem_key, request_hash, status, response_status, response_body, claimed_at.
 */
public final class Idempotency {

    public static final int STALE_AFTER_SECONDS = 30;
    private static final Pattern TABLE = Pattern.compile("[a-z][a-z0-9_]*");

    /** The outcome of a claim: either a fresh claim, or a stored result to return as is. */
    public record Claim(boolean replay, int status, String body) {
        static Claim fresh() {
            return new Claim(false, 0, null);
        }
    }

    private final JdbcClient jdbc;
    private final String table;
    /** The claims this thread owns, by key: the {@code claimed_at} each claim was given. */
    private final ThreadLocal<Map<String, OffsetDateTime>> owned = ThreadLocal.withInitial(HashMap::new);

    public Idempotency(JdbcClient jdbc, String table) {
        if (!TABLE.matcher(table).matches()) {
            throw new IllegalArgumentException("bad table name");
        }
        this.jdbc = jdbc;
        this.table = table;
    }

    private static String id(String tenantId, String operation, String key) {
        return tenantId + '\u0000' + operation + '\u0000' + key;
    }

    public Claim claim(String tenantId, String operation, String key, String requestHash) {
        owned.get().remove(id(tenantId, operation, key));
        Optional<OffsetDateTime> inserted = jdbc.sql("INSERT INTO " + table + " (tenant_id, operation, idem_key, request_hash, status, claimed_at) "
                        + "VALUES (?, ?, ?, ?, 'IN_PROGRESS', now()) ON CONFLICT DO NOTHING RETURNING claimed_at")
                .params(tenantId, operation, key, requestHash).query((rs, n) -> rs.getObject(1, OffsetDateTime.class)).optional();
        if (inserted.isPresent()) {
            owned.get().put(id(tenantId, operation, key), inserted.get());
            return Claim.fresh();
        }
        Optional<Row> existing = jdbc.sql("SELECT request_hash, status, response_status, response_body FROM " + table
                        + " WHERE tenant_id = ? AND operation = ? AND idem_key = ?")
                .params(tenantId, operation, key)
                .query((rs, n) -> new Row(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getString(4))).optional();
        if (existing.isEmpty()) {
            return claim(tenantId, operation, key, requestHash); // abandoned between the two statements
        }
        Row row = existing.get();
        if (!row.hash.equals(requestHash)) {
            throw ProblemException.unprocessable("IDEMPOTENCY_KEY_REUSE_MISMATCH", "Idempotency key reused",
                    "This Idempotency-Key was used with a different request. Use a new key for a new request.");
        }
        if ("COMPLETED".equals(row.status)) {
            return new Claim(true, row.responseStatus, row.responseBody);
        }
        Optional<OffsetDateTime> taken = jdbc.sql("UPDATE " + table + " SET claimed_at = now() WHERE tenant_id = ? AND operation = ? AND idem_key = ? "
                        + "AND status = 'IN_PROGRESS' AND claimed_at < now() - make_interval(secs => ?) RETURNING claimed_at")
                .params(tenantId, operation, key, STALE_AFTER_SECONDS).query((rs, n) -> rs.getObject(1, OffsetDateTime.class)).optional();
        if (taken.isPresent()) {
            owned.get().put(id(tenantId, operation, key), taken.get());
            return Claim.fresh();
        }
        throw new ProblemException(409, "IDEMPOTENCY_IN_FLIGHT", "Request in progress",
                "The first request with this Idempotency-Key is still running. Retry in a second.");
    }

    /**
     * Stores the result of the claim this request owns. Where the call runs inside the transaction that wrote the effect, a
     * lost claim fails with {@code IDEMPOTENCY_IN_FLIGHT} (409) and that transaction rolls back. Where the effect ran outside a
     * transaction and the answer is stored afterwards, the effect stays and the caller gets the 409. A thread that holds no
     * claim for the key cannot complete it: that is an {@link IllegalStateException}. The owner mark stays until the
     * surrounding transaction has committed, so a failed commit can still be followed by {@link #abandon}.
     */
    public void complete(String tenantId, String operation, String key, int status, String body) {
        String id = id(tenantId, operation, key);
        OffsetDateTime mine = owned.get().get(id);
        if (mine == null) {
            throw new IllegalStateException("this thread holds no claim on the Idempotency-Key " + operation + "; claim it first");
        }
        int done = jdbc.sql("UPDATE " + table + " SET status = 'COMPLETED', response_status = ?, response_body = ? "
                        + "WHERE tenant_id = ? AND operation = ? AND idem_key = ? AND status = 'IN_PROGRESS' AND claimed_at = ?")
                .params(status, body, tenantId, operation, key, mine).update();
        if (done == 0) {
            owned.get().remove(id);
            throw new ProblemException(409, "IDEMPOTENCY_IN_FLIGHT", "Request in progress",
                    "Another request with this Idempotency-Key took over while this one was running. Retry in a second.");
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            Map<String, OffsetDateTime> marks = owned.get();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    marks.remove(id);
                }
            });
        } else {
            owned.get().remove(id);
        }
    }

    /**
     * Frees a claim whose effect did not happen, so the caller may retry with the same key. Only the owner's claim is freed;
     * a thread with no mark frees nothing (the key is free again after {@link #STALE_AFTER_SECONDS} seconds).
     */
    public void abandon(String tenantId, String operation, String key) {
        OffsetDateTime mine = owned.get().remove(id(tenantId, operation, key));
        if (mine == null) {
            return;
        }
        jdbc.sql("DELETE FROM " + table + " WHERE tenant_id = ? AND operation = ? AND idem_key = ? AND status = 'IN_PROGRESS' AND claimed_at = ?")
                .params(tenantId, operation, key, mine).update();
    }

    /** SHA-256 of the canonical request text. */
    public static String hash(String requestText) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(requestText.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private record Row(String hash, String status, int responseStatus, String responseBody) {
    }
}
