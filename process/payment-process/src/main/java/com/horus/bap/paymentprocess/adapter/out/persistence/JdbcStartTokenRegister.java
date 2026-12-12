package com.horus.bap.paymentprocess.adapter.out.persistence;

import com.horus.bap.paymentprocess.application.port.out.StartTokenRegister;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcStartTokenRegister implements StartTokenRegister {

    private final JdbcClient jdbc;
    private final Clock clock;

    public JdbcStartTokenRegister(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public boolean consume(String tenantId, String jti, Instant retainUntil) {
        jdbc.sql("DELETE FROM prc_start_token_jti WHERE expires_at < :now").param("now", Timestamp.from(clock.instant())).update();
        return jdbc.sql("INSERT INTO prc_start_token_jti (tenant_id, jti, expires_at) VALUES (:t, :j, :e) ON CONFLICT DO NOTHING")
                .param("t", tenantId).param("j", jti).param("e", Timestamp.from(retainUntil)).update() == 1;
    }

    @Override
    public void recordRefusal(String tenantId, String reason, String azp, String customerId, String jti) {
        jdbc.sql("INSERT INTO prc_start_token_refusal (tenant_id, occurred_at, reason, azp, customer_id, jti) VALUES (:t, :now, :r, :a, :c, :j)")
                .param("t", tenantId == null || tenantId.isBlank() ? "-" : tenantId).param("now", Timestamp.from(clock.instant()))
                .param("r", reason).param("a", azp).param("c", customerId).param("j", jti).update();
    }
}
