package com.horus.bap.payments.adapter.out.persistence;

import com.horus.bap.commons.web.Ulid;
import com.horus.bap.payments.application.port.out.NameCheckRenewalStore;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/** {@code pay_name_check_renewal} (V57), append-only, and the two tables that record a release. */
public class JdbcNameCheckRenewalStore implements NameCheckRenewalStore {

    private final JdbcClient jdbc;

    public JdbcNameCheckRenewalStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean released(String tenantId, String paymentId, String partyId) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM pay_callback_hold
                                WHERE tenant_id = :t AND payment_id = :p AND party_id = :party AND status = 'RELEASED')
                    OR EXISTS (SELECT 1 FROM pay_held_payment_decision
                                WHERE tenant_id = :t AND payment_id = :p AND outcome = 'RELEASE' AND status = 'APPROVED')""")
                .param("t", tenantId).param("p", paymentId).param("party", partyId).query(Boolean.class).single();
    }

    @Override
    public Optional<String> paymentOf(String tenantId, String lookupId) {
        return jdbc.sql("""
                SELECT payment_id FROM pay_order
                 WHERE tenant_id = :t AND creditor->>'kind' = 'PROXY' AND creditor->>'proxyLookupId' = :l""")
                .param("t", tenantId).param("l", lookupId).query(String.class).optional();
    }

    @Override
    public Optional<Renewal> renewed(String tenantId, String paymentId) {
        return jdbc.sql("SELECT * FROM pay_name_check_renewal WHERE tenant_id = :t AND payment_id = :p AND outcome = 'RENEWED'")
                .param("t", tenantId).param("p", paymentId)
                .query((rs, n) -> new Renewal(rs.getString("tenant_id"), rs.getString("payment_id"), rs.getString("lookup_id"),
                        rs.getString("submit_key"), rs.getString("reason"), rs.getString("old_reference"), rs.getString("new_reference"),
                        rs.getTimestamp("old_expires_at").toInstant(), rs.getTimestamp("new_expires_at").toInstant(),
                        rs.getTimestamp("at").toInstant()))
                .optional();
    }

    @Override
    public void save(Renewal r) {
        jdbc.sql("""
                INSERT INTO pay_name_check_renewal (tenant_id, renewal_id, payment_id, lookup_id, submit_key, outcome, reason, old_reference,
                    new_reference, old_expires_at, new_expires_at, at)
                VALUES (:t, :id, :p, :l, :k, :o, :r, :or, :nr, :oe, :ne, :at)""")
                .param("t", r.tenantId()).param("id", Ulid.prefixed("ncr")).param("p", r.paymentId()).param("l", r.lookupId())
                .param("k", r.submitKey()).param("o", r.reason() == null ? "RENEWED" : "REFUSED").param("r", r.reason())
                .param("or", r.oldReference()).param("nr", r.newReference()).param("oe", ts(r.oldEnd())).param("ne", ts(r.newEnd()))
                .param("at", ts(r.at())).update();
    }

    private static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }
}
