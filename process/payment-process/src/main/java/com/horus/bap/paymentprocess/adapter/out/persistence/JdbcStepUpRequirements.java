package com.horus.bap.paymentprocess.adapter.out.persistence;

import com.horus.bap.paymentprocess.application.port.out.StepUpRequirements;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcStepUpRequirements implements StepUpRequirements {

    private final JdbcClient jdbc;
    private final Clock clock;
    private final Duration retention;

    public JdbcStepUpRequirements(JdbcClient jdbc, Clock clock, Duration retention) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.retention = retention;
    }

    @Override
    public Instant open(String tenantId, String paymentId, Requirement r, Instant confirmBy) {
        jdbc.sql("DELETE FROM prc_step_up_requirement WHERE created_at < :cutoff")
                .param("cutoff", Timestamp.from(clock.instant().minus(retention))).update();
        return jdbc.sql("""
                INSERT INTO prc_step_up_requirement AS w (tenant_id, payment_id, auth_kind, reason_code, created_at, confirm_by, wait_state)
                VALUES (:t, :p, :k, :c, :now, :by, 'WAITING')
                ON CONFLICT (tenant_id, payment_id) DO UPDATE SET auth_kind = EXCLUDED.auth_kind, reason_code = EXCLUDED.reason_code,
                    confirm_by = COALESCE(w.confirm_by, EXCLUDED.confirm_by), wait_state = COALESCE(w.wait_state, EXCLUDED.wait_state)
                RETURNING confirm_by
                """).param("t", tenantId).param("p", paymentId).param("k", r.kind()).param("c", r.reasonCode())
                .param("now", Timestamp.from(clock.instant())).param("by", Timestamp.from(confirmBy))
                .query((rs, n) -> rs.getTimestamp("confirm_by").toInstant()).single();
    }

    @Override
    public void close(String tenantId, String paymentId, End end) {
        jdbc.sql("""
                UPDATE prc_step_up_requirement SET wait_state = :s, ended_at = :now
                WHERE tenant_id = :t AND payment_id = :p AND wait_state = 'WAITING'
                """).param("s", end.name()).param("now", Timestamp.from(clock.instant())).param("t", tenantId).param("p", paymentId).update();
    }

    @Override
    public Optional<Instant> confirmBy(String tenantId, String paymentId) {
        return jdbc.sql("SELECT confirm_by FROM prc_step_up_requirement WHERE tenant_id = :t AND payment_id = :p AND confirm_by IS NOT NULL")
                .param("t", tenantId).param("p", paymentId)
                .query((rs, n) -> rs.getTimestamp("confirm_by").toInstant()).optional();
    }

    @Override
    public List<ToConfirm> findToConfirm(String tenantId, String customerId, Instant now, Instant notConfirmedSince, int limit) {
        List<ToConfirm> found = new ArrayList<>(jdbc.sql("""
                SELECT w.payment_id, w.confirm_by FROM prc_step_up_requirement w
                JOIN prc_payment_case c ON c.tenant_id = w.tenant_id AND c.payment_id = w.payment_id
                WHERE w.tenant_id = :t AND c.customer_id = :c AND c.status = 'PENDING' AND w.wait_state = 'WAITING' AND w.confirm_by > :now
                ORDER BY w.confirm_by, w.payment_id
                LIMIT :n""").param("t", tenantId).param("c", customerId).param("now", Timestamp.from(now)).param("n", limit)
                .query((rs, n) -> new ToConfirm(rs.getString("payment_id"), rs.getTimestamp("confirm_by").toInstant(), true)).list());
        found.addAll(jdbc.sql("""
                SELECT w.payment_id, w.confirm_by FROM prc_step_up_requirement w
                JOIN prc_payment_case c ON c.tenant_id = w.tenant_id AND c.payment_id = w.payment_id
                WHERE w.tenant_id = :t AND c.customer_id = :c AND w.wait_state = 'NOT_CONFIRMED' AND w.ended_at > :since
                ORDER BY w.ended_at DESC, w.payment_id DESC
                LIMIT :n""").param("t", tenantId).param("c", customerId).param("since", Timestamp.from(notConfirmedSince)).param("n", limit)
                .query((rs, n) -> new ToConfirm(rs.getString("payment_id"), rs.getTimestamp("confirm_by").toInstant(), false)).list());
        return found;
    }

    @Override
    public void notNeeded(String tenantId, String paymentId) {
        jdbc.sql("""
                INSERT INTO prc_step_up_requirement (tenant_id, payment_id, auth_kind, reason_code, created_at)
                VALUES (:t, :p, :k, 'OK', :now) ON CONFLICT (tenant_id, payment_id) DO NOTHING
                """).param("t", tenantId).param("p", paymentId).param("k", Requirement.NONE)
                .param("now", Timestamp.from(clock.instant())).update();
    }

    @Override
    public Optional<Requirement> find(String tenantId, String paymentId) {
        return jdbc.sql("SELECT auth_kind, reason_code FROM prc_step_up_requirement WHERE tenant_id = :t AND payment_id = :p")
                .param("t", tenantId).param("p", paymentId)
                .query((rs, n) -> new Requirement(rs.getString("auth_kind"), rs.getString("reason_code"))).optional();
    }
}
