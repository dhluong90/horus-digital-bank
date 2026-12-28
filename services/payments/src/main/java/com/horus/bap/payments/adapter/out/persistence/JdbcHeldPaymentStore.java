package com.horus.bap.payments.adapter.out.persistence;

import static com.horus.bap.payments.adapter.out.persistence.JdbcReturnStore.instant;
import static com.horus.bap.payments.adapter.out.persistence.JdbcReturnStore.ts;

import com.horus.bap.payments.application.port.out.HeldPaymentStore;
import com.horus.bap.payments.domain.model.HoldTime;
import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The hold table of V54, with {@code waited_from} of V55. Every statement carries the tenant. */
public class JdbcHeldPaymentStore implements HeldPaymentStore {

    private final JdbcClient jdbc;

    public JdbcHeldPaymentStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Instant now() {
        return jdbc.sql("SELECT clock_timestamp()").query((rs, n) -> rs.getTimestamp(1).toInstant()).single();
    }

    @Override
    public void saveHold(String tenantId, String paymentId, HoldTime hold, boolean waitsForDecision) {
        jdbc.sql("""
                INSERT INTO pay_held_payment (tenant_id, payment_id, held_at, ends_at, waited_from)
                VALUES (:t, :p, :h, :e, CASE WHEN :w THEN CAST(:h AS timestamptz) END)
                ON CONFLICT (tenant_id, payment_id) DO UPDATE
                SET held_at = EXCLUDED.held_at, ends_at = EXCLUDED.ends_at, waited_from = EXCLUDED.waited_from""")
                .param("t", tenantId).param("p", paymentId).param("h", ts(hold.heldAt())).param("e", ts(hold.endsAt()))
                .param("w", waitsForDecision).update();
    }

    @Override
    public Optional<HoldTime> findHold(String tenantId, String paymentId) {
        return jdbc.sql("SELECT held_at, ends_at FROM pay_held_payment WHERE tenant_id = :t AND payment_id = :p")
                .param("t", tenantId).param("p", paymentId)
                .query((rs, n) -> new HoldTime(instant(rs, "held_at"), instant(rs, "ends_at"))).optional();
    }

    @Override
    public boolean waitsForDecision(String tenantId, String paymentId) {
        return jdbc.sql("SELECT count(*) FROM pay_held_payment WHERE tenant_id = :t AND payment_id = :p AND waited_from = held_at")
                .param("t", tenantId).param("p", paymentId).query(Integer.class).single() == 1;
    }
}
