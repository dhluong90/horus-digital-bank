package com.horus.bap.paymentprocess.adapter.out.persistence;

import com.horus.bap.paymentprocess.application.port.out.StepUpRequirements;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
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
    public void record(String tenantId, String paymentId, Requirement r) {
        jdbc.sql("DELETE FROM prc_step_up_requirement WHERE created_at < :cutoff")
                .param("cutoff", Timestamp.from(clock.instant().minus(retention))).update();
        jdbc.sql("""
                INSERT INTO prc_step_up_requirement (tenant_id, payment_id, auth_kind, reason_code, created_at)
                VALUES (:t, :p, :k, :c, :now)
                ON CONFLICT (tenant_id, payment_id) DO UPDATE SET auth_kind = EXCLUDED.auth_kind, reason_code = EXCLUDED.reason_code
                """).param("t", tenantId).param("p", paymentId).param("k", r.kind()).param("c", r.reasonCode())
                .param("now", Timestamp.from(clock.instant())).update();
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
