package com.horus.bap.iam.adapter.out.persistence;

import com.horus.bap.iam.application.port.out.StepUpStore;
import com.horus.bap.iam.domain.model.StepUpChallenge;
import com.horus.bap.iam.domain.model.StepUpStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcStepUpStore implements StepUpStore {

    private static final String COLUMNS = """
            tenant_id, challenge_id, party_id, action, method, binding_hash, verifier_state, status, attempts, max_attempts,
            created_at, expires_at, verified_at, token_hash, token_expires_at, consume_key, consumed_at""";

    private final JdbcClient jdbc;

    public JdbcStepUpStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(StepUpChallenge c) {
        jdbc.sql("INSERT INTO iam_step_up_challenge (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(c.tenantId(), c.challengeId(), c.partyId(), c.action(), c.method(), c.bindingHash(), c.verifierState(),
                        c.status().name(), c.attempts(), c.maxAttempts(), ts(c.createdAt()), ts(c.expiresAt()), ts(c.verifiedAt()),
                        c.tokenHash(), ts(c.tokenExpiresAt()), c.consumeKey(), ts(c.consumedAt()))
                .update();
    }

    @Override
    public void lockParty(String tenantId, String partyId) {
        // Transaction-scoped: released at commit or rollback. hashtextextended gives a 64-bit key per tenant and customer.
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))").param("iam-step-up:" + tenantId + ":" + partyId)
                .query((rs, n) -> 1).list();
    }

    @Override
    public Optional<StepUpChallenge> find(String tenantId, String challengeId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM iam_step_up_challenge WHERE tenant_id = ? AND challenge_id = ?")
                .params(tenantId, challengeId).query(JdbcStepUpStore::map).optional();
    }

    @Override
    public int countLockedSince(String tenantId, String partyId, Instant since) {
        return jdbc.sql("SELECT count(*) FROM iam_step_up_challenge WHERE tenant_id = ? AND party_id = ? AND status = 'LOCKED' AND created_at >= ?")
                .params(tenantId, partyId, ts(since)).query(Integer.class).single();
    }

    @Override
    public Optional<StepUpChallenge> lock(String tenantId, String challengeId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM iam_step_up_challenge WHERE tenant_id = ? AND challenge_id = ? FOR UPDATE")
                .params(tenantId, challengeId).query(JdbcStepUpStore::map).optional();
    }

    @Override
    public Optional<StepUpChallenge> lockByTokenHash(String tenantId, String tokenHash) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM iam_step_up_challenge WHERE tenant_id = ? AND token_hash = ? FOR UPDATE")
                .params(tenantId, tokenHash).query(JdbcStepUpStore::map).optional();
    }

    @Override
    public void update(StepUpChallenge c) {
        jdbc.sql("""
                        UPDATE iam_step_up_challenge
                        SET status = ?, attempts = ?, verified_at = ?, token_hash = ?, token_expires_at = ?,
                            consume_key = ?, consumed_at = ?
                        WHERE tenant_id = ? AND challenge_id = ?
                        """)
                .params(c.status().name(), c.attempts(), ts(c.verifiedAt()), c.tokenHash(), ts(c.tokenExpiresAt()),
                        c.consumeKey(), ts(c.consumedAt()), c.tenantId(), c.challengeId())
                .update();
    }

    @Override
    public int expirePending(String tenantId, String partyId) {
        return jdbc.sql("UPDATE iam_step_up_challenge SET status = 'EXPIRED' WHERE tenant_id = ? AND party_id = ? AND status = 'PENDING'")
                .params(tenantId, partyId).update();
    }

    @Override
    public int countIssuedSince(String tenantId, String partyId, Instant since) {
        return jdbc.sql("SELECT count(*) FROM iam_step_up_challenge WHERE tenant_id = ? AND party_id = ? AND created_at >= ?")
                .params(tenantId, partyId, ts(since)).query(Integer.class).single();
    }

    private static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    private static StepUpChallenge map(ResultSet rs, int row) throws SQLException {
        return new StepUpChallenge(rs.getString("tenant_id"), rs.getString("challenge_id"), rs.getString("party_id"),
                rs.getString("action"), rs.getString("method"), rs.getString("binding_hash"), rs.getString("verifier_state"),
                StepUpStatus.valueOf(rs.getString("status")), rs.getInt("attempts"), rs.getInt("max_attempts"),
                instant(rs, "created_at"), instant(rs, "expires_at"), instant(rs, "verified_at"), rs.getString("token_hash"),
                instant(rs, "token_expires_at"), rs.getString("consume_key"), instant(rs, "consumed_at"));
    }
}
