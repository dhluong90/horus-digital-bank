package com.horus.bap.paymentprocess.adapter.out.persistence;

import com.horus.bap.paymentprocess.application.port.out.StepUpTokenVault;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcStepUpTokenVault implements StepUpTokenVault {

    private final JdbcClient jdbc;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public JdbcStepUpTokenVault(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public String put(String tenantId, String paymentId, String token, Instant expiresAt) {
        jdbc.sql("DELETE FROM prc_step_up_token WHERE expires_at < :now").param("now", Timestamp.from(clock.instant())).update();
        byte[] raw = new byte[18];
        random.nextBytes(raw);
        String ref = "tref_" + Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        jdbc.sql("INSERT INTO prc_step_up_token (tenant_id, token_ref, payment_id, token, expires_at) VALUES (:t, :r, :p, :k, :e)")
                .param("t", tenantId).param("r", ref).param("p", paymentId).param("k", token).param("e", Timestamp.from(expiresAt)).update();
        return ref;
    }

    @Override
    public Optional<String> find(String tenantId, String tokenRef) {
        return jdbc.sql("SELECT token FROM prc_step_up_token WHERE tenant_id = :t AND token_ref = :r AND expires_at > :now")
                .param("t", tenantId).param("r", tokenRef).param("now", Timestamp.from(clock.instant())).query(String.class).optional();
    }

    @Override
    public void discard(String tenantId, String tokenRef) {
        jdbc.sql("DELETE FROM prc_step_up_token WHERE tenant_id = :t AND token_ref = :r").param("t", tenantId).param("r", tokenRef).update();
    }
}
