package com.horus.bap.paymentprocess.adapter.out.persistence;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.out.DuplicatePrompts;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcDuplicatePrompts implements DuplicatePrompts {

    private final JdbcClient jdbc;
    private final Clock clock;
    private final Duration retention;

    public JdbcDuplicatePrompts(JdbcClient jdbc, Clock clock, Duration retention) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.retention = retention;
    }

    @Override
    public void open(String tenantId, String paymentId, Prompt p, String actor) {
        jdbc.sql("DELETE FROM prc_duplicate_prompt WHERE created_at < :cutoff")
                .param("cutoff", Timestamp.from(clock.instant().minus(retention))).update();
        jdbc.sql("""
                WITH up AS (
                INSERT INTO prc_duplicate_prompt (tenant_id, payment_id, earlier_payment_id, payee_name_masked, amount_minor, currency,
                    earlier_created_at, state, created_at)
                VALUES (:t, :p, :e, :n, :a, :c, :ec, 'WAITING', :now)
                ON CONFLICT (tenant_id, payment_id) DO UPDATE SET earlier_payment_id = EXCLUDED.earlier_payment_id,
                    payee_name_masked = EXCLUDED.payee_name_masked, amount_minor = EXCLUDED.amount_minor, currency = EXCLUDED.currency,
                    earlier_created_at = EXCLUDED.earlier_created_at
                WHERE prc_duplicate_prompt.state = 'WAITING'
                RETURNING tenant_id, payment_id, earlier_payment_id)
                INSERT INTO prc_duplicate_audit (tenant_id, payment_id, event, actor, earlier_payment_id, occurred_at)
                SELECT tenant_id, payment_id, 'PROMPTED', :actor, earlier_payment_id, :now FROM up
                """).param("actor", actor).param("t", tenantId).param("p", paymentId).param("e", p.earlierPaymentId()).param("n", p.payeeNameMasked())
                .param("a", p.amount().minorUnits()).param("c", p.amount().currency().getCurrencyCode())
                .param("ec", Timestamp.from(p.earlierCreatedAt())).param("now", Timestamp.from(p.waitingSince())).update();
    }

    @Override
    public Optional<Prompt> waiting(String tenantId, String paymentId) {
        return jdbc.sql("""
                SELECT earlier_payment_id, payee_name_masked, amount_minor, currency, earlier_created_at, created_at
                  FROM prc_duplicate_prompt WHERE tenant_id = :t AND payment_id = :p AND state = 'WAITING'""")
                .param("t", tenantId).param("p", paymentId)
                .query((rs, n) -> new Prompt(rs.getString("earlier_payment_id"), rs.getString("payee_name_masked"),
                        Money.ofMinor(rs.getString("currency").trim(), rs.getLong("amount_minor")),
                        rs.getTimestamp("earlier_created_at").toInstant(), rs.getTimestamp("created_at").toInstant()))
                .optional();
    }

    @Override
    public boolean close(String tenantId, String paymentId, String state, String actor) {
        return jdbc.sql("""
                WITH closed AS (
                UPDATE prc_duplicate_prompt SET state = :s, answered_at = :now
                 WHERE tenant_id = :t AND payment_id = :p AND state = 'WAITING'
                RETURNING tenant_id, payment_id, earlier_payment_id, state)
                INSERT INTO prc_duplicate_audit (tenant_id, payment_id, event, actor, earlier_payment_id, occurred_at)
                SELECT tenant_id, payment_id, state, :actor, earlier_payment_id, :now FROM closed""")
                .param("actor", actor).param("s", state).param("now", Timestamp.from(clock.instant())).param("t", tenantId).param("p", paymentId).update() > 0;
    }
}
