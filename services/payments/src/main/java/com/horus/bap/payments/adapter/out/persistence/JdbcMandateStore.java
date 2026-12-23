package com.horus.bap.payments.adapter.out.persistence;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.out.MandateStore;
import com.horus.bap.payments.domain.model.MandateDebit;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Debits advised by the hub, the inbox of its mandate events, the unconfirmed cancels and the use of step-ups. Every query names the tenant. */
public class JdbcMandateStore implements MandateStore {

    private final JdbcClient jdbc;

    public JdbcMandateStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean firstSeen(String tenantId, String eventId, String eventType, String mandateId, Instant at) {
        return jdbc.sql("""
                INSERT INTO pay_mandate_inbox (tenant_id, event_id, event_type, mandate_id, received_at)
                VALUES (:t, :e, :type, :m, :at) ON CONFLICT DO NOTHING""")
                .param("t", tenantId).param("e", eventId).param("type", eventType).param("m", mandateId)
                .param("at", Timestamp.from(at)).update() == 1;
    }

    @Override
    public boolean insertDebit(MandateDebit d) {
        return jdbc.sql("""
                INSERT INTO pay_mandate_debit (tenant_id, debit_id, mandate_id, customer_id, currency, amount_minor, outcome,
                    reason_code, dispute_claim, advised_at)
                VALUES (:t, :id, :m, :c, :cur, :amt, :o, :r, :d, :at) ON CONFLICT DO NOTHING""")
                .param("t", d.tenantId()).param("id", d.debitId()).param("m", d.mandateId()).param("c", d.customerId())
                .param("cur", d.amount().currency().getCurrencyCode()).param("amt", d.amount().minorUnits())
                .param("o", d.outcome()).param("r", d.reasonCode()).param("d", d.disputeClaim())
                .param("at", Timestamp.from(d.advisedAt())).update() == 1;
    }

    @Override
    public Map<String, List<MandateDebit>> recentDebits(String tenantId, String customerId, Set<String> mandateIds, int limit) {
        Map<String, List<MandateDebit>> out = new LinkedHashMap<>();
        if (mandateIds.isEmpty()) {
            return out;
        }
        // Newest first; the cap is applied per mandate here, on at most one customer's debits.
        List<MandateDebit> rows = jdbc.sql("""
                SELECT * FROM pay_mandate_debit WHERE tenant_id = :t AND customer_id = :c AND mandate_id IN (:ids)
                ORDER BY advised_at DESC, debit_id DESC""")
                .param("t", tenantId).param("c", customerId).param("ids", new ArrayList<>(mandateIds))
                .query((rs, n) -> new MandateDebit(rs.getString("tenant_id"), rs.getString("debit_id"), rs.getString("mandate_id"),
                        rs.getString("customer_id"), Money.ofMinor(rs.getString("currency"), rs.getLong("amount_minor")),
                        rs.getString("outcome"), rs.getString("reason_code"), rs.getBoolean("dispute_claim"),
                        rs.getTimestamp("advised_at").toInstant()))
                .list();
        for (MandateDebit d : rows) {
            List<MandateDebit> forMandate = out.computeIfAbsent(d.mandateId(), k -> new ArrayList<>());
            if (forMandate.size() < limit) {
                forMandate.add(d);
            }
        }
        return out;
    }

    @Override
    public boolean useStepUp(String tenantId, String authorisationRef, String subject, Instant at) {
        int used = jdbc.sql("""
                INSERT INTO pay_step_up_use (tenant_id, authorisation_ref, payment_id, used_at)
                VALUES (:t, :ref, :s, :at) ON CONFLICT DO NOTHING""")
                .param("t", tenantId).param("ref", authorisationRef).param("s", subject).param("at", Timestamp.from(at)).update();
        if (used == 1) {
            return true;
        }
        // Seen before: only the same subject may see it again (a repeat of the same call after a timeout).
        return jdbc.sql("SELECT count(*) FROM pay_step_up_use WHERE tenant_id = :t AND authorisation_ref = :ref AND payment_id = :s")
                .param("t", tenantId).param("ref", authorisationRef).param("s", subject).query(Long.class).single() == 1;
    }

    @Override
    public void markCancelling(String tenantId, String customerId, String mandateId, Instant at) {
        jdbc.sql("""
                INSERT INTO pay_mandate_cancelling (tenant_id, mandate_id, customer_id, requested_at)
                VALUES (:t, :m, :c, :at) ON CONFLICT DO NOTHING""")
                .param("t", tenantId).param("m", mandateId).param("c", customerId).param("at", Timestamp.from(at)).update();
    }

    @Override
    public void clearCancelling(String tenantId, String customerId, String mandateId) {
        jdbc.sql("DELETE FROM pay_mandate_cancelling WHERE tenant_id = :t AND mandate_id = :m AND customer_id = :c")
                .param("t", tenantId).param("m", mandateId).param("c", customerId).update();
    }

    @Override
    public Set<String> cancelling(String tenantId, String customerId) {
        return new HashSet<>(jdbc.sql("SELECT mandate_id FROM pay_mandate_cancelling WHERE tenant_id = :t AND customer_id = :c")
                .param("t", tenantId).param("c", customerId).query(String.class).list());
    }
}
