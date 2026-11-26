package com.horus.bap.commons.web;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Idempotency store for a service's own database (AP-08). One table per service, key {@code (tenant_id, operation, idem_key)}.
 *
 * <p>The protocol has three calls. {@link #claim} runs in its own short transaction and either returns a stored result
 * (replay), a fresh claim, or fails with {@code IDEMPOTENCY_KEY_REUSE_MISMATCH} (422) or {@code IDEMPOTENCY_IN_FLIGHT} (409).
 * {@link #complete} stores the result and must run in the same transaction as the effect. {@link #abandon} frees the key
 * when the effect failed in a way the caller may retry, such as a core that was down. A claim that was never completed
 * can be taken over after {@link #STALE_AFTER_SECONDS} seconds, so a crashed request does not block the key forever.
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

    public Idempotency(JdbcClient jdbc, String table) {
        if (!TABLE.matcher(table).matches()) {
            throw new IllegalArgumentException("bad table name");
        }
        this.jdbc = jdbc;
        this.table = table;
    }

    public Claim claim(String tenantId, String operation, String key, String requestHash) {
        int inserted = jdbc.sql("INSERT INTO " + table + " (tenant_id, operation, idem_key, request_hash, status, claimed_at) "
                        + "VALUES (?, ?, ?, ?, 'IN_PROGRESS', now()) ON CONFLICT DO NOTHING")
                .params(tenantId, operation, key, requestHash).update();
        if (inserted == 1) {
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
        int taken = jdbc.sql("UPDATE " + table + " SET claimed_at = now() WHERE tenant_id = ? AND operation = ? AND idem_key = ? "
                        + "AND status = 'IN_PROGRESS' AND claimed_at < now() - make_interval(secs => ?)")
                .params(tenantId, operation, key, STALE_AFTER_SECONDS).update();
        if (taken == 1) {
            return Claim.fresh();
        }
        throw new ProblemException(409, "IDEMPOTENCY_IN_FLIGHT", "Request in progress",
                "The first request with this Idempotency-Key is still running. Retry in a second.");
    }

    /** Stores the result. Call it inside the transaction that wrote the effect. */
    public void complete(String tenantId, String operation, String key, int status, String body) {
        jdbc.sql("UPDATE " + table + " SET status = 'COMPLETED', response_status = ?, response_body = ? "
                        + "WHERE tenant_id = ? AND operation = ? AND idem_key = ?")
                .params(status, body, tenantId, operation, key).update();
    }

    /** Frees a claim whose effect did not happen, so the caller may retry with the same key. */
    public void abandon(String tenantId, String operation, String key) {
        jdbc.sql("DELETE FROM " + table + " WHERE tenant_id = ? AND operation = ? AND idem_key = ? AND status = 'IN_PROGRESS'")
                .params(tenantId, operation, key).update();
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
