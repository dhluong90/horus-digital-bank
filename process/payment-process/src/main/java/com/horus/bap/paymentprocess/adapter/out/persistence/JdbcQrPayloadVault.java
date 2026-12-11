package com.horus.bap.paymentprocess.adapter.out.persistence;

import com.horus.bap.paymentprocess.application.port.out.QrPayloadVault;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcQrPayloadVault implements QrPayloadVault {

    private final JdbcClient jdbc;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public JdbcQrPayloadVault(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public String put(String tenantId, String paymentId, String payload, Instant expiresAt) {
        jdbc.sql("DELETE FROM prc_qr_payload WHERE expires_at < :now").param("now", Timestamp.from(clock.instant())).update();
        byte[] raw = new byte[18];
        random.nextBytes(raw);
        String ref = "qref_" + Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        jdbc.sql("INSERT INTO prc_qr_payload (tenant_id, qr_ref, payment_id, payload, expires_at) VALUES (:t, :r, :p, :k, :e)")
                .param("t", tenantId).param("r", ref).param("p", paymentId).param("k", payload).param("e", Timestamp.from(expiresAt)).update();
        return ref;
    }

    @Override
    public Optional<String> find(String tenantId, String qrRef) {
        return jdbc.sql("SELECT payload FROM prc_qr_payload WHERE tenant_id = :t AND qr_ref = :r AND expires_at > :now")
                .param("t", tenantId).param("r", qrRef).param("now", Timestamp.from(clock.instant())).query(String.class).optional();
    }

    @Override
    public void discard(String tenantId, String qrRef) {
        jdbc.sql("DELETE FROM prc_qr_payload WHERE tenant_id = :t AND qr_ref = :r").param("t", tenantId).param("r", qrRef).update();
    }
}
