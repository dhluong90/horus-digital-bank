package com.horus.bap.payments.adapter.out.persistence;

import static com.horus.bap.payments.adapter.out.persistence.JdbcReturnStore.instant;
import static com.horus.bap.payments.adapter.out.persistence.JdbcReturnStore.ts;

import com.horus.bap.payments.application.port.out.RecallStore;
import com.horus.bap.payments.domain.model.Recall;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcRecallStore implements RecallStore {

    private final JdbcClient jdbc;

    public JdbcRecallStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insert(Recall r) {
        return jdbc.sql("""
                INSERT INTO pay_recall (tenant_id, recall_id, payment_id, party_id, reason, iso_reason, evidence, status, maker_id,
                    case_reference, requested_at)
                VALUES (:t, :id, :p, :party, :reason, :iso, :ev, :s, :maker, :case, :at) ON CONFLICT DO NOTHING""")
                .param("t", r.tenantId()).param("id", r.recallId()).param("p", r.paymentId()).param("party", r.partyId())
                .param("reason", r.reason()).param("iso", r.isoReason()).param("ev", r.evidence()).param("s", r.status().name())
                .param("maker", r.makerId()).param("case", r.caseReference()).param("at", ts(r.requestedAt())).update() == 1;
    }

    @Override
    public Optional<Recall> find(String tenantId, String recallId) {
        return jdbc.sql("SELECT * FROM pay_recall WHERE tenant_id = :t AND recall_id = :id")
                .param("t", tenantId).param("id", recallId).query(JdbcRecallStore::map).optional();
    }

    @Override
    public Optional<Recall> findForUpdate(String tenantId, String recallId) {
        return jdbc.sql("SELECT * FROM pay_recall WHERE tenant_id = :t AND recall_id = :id FOR UPDATE")
                .param("t", tenantId).param("id", recallId).query(JdbcRecallStore::map).optional();
    }

    @Override
    public Optional<Recall> latestForPayment(String tenantId, String paymentId) {
        return jdbc.sql("SELECT * FROM pay_recall WHERE tenant_id = :t AND payment_id = :p ORDER BY requested_at DESC, recall_id DESC LIMIT 1")
                .param("t", tenantId).param("p", paymentId).query(JdbcRecallStore::map).optional();
    }

    @Override
    public Optional<Recall> findByHubRecallId(String tenantId, String hubRecallId) {
        return jdbc.sql("SELECT * FROM pay_recall WHERE tenant_id = :t AND hub_recall_id = :h")
                .param("t", tenantId).param("h", hubRecallId).query(JdbcRecallStore::map).optional();
    }

    @Override
    public Optional<Recall> sentForPayment(String tenantId, String paymentId) {
        return jdbc.sql("SELECT * FROM pay_recall WHERE tenant_id = :t AND payment_id = :p AND status = 'SENT'")
                .param("t", tenantId).param("p", paymentId).query(JdbcRecallStore::map).optional();
    }

    @Override
    public java.util.List<Recall> listByStatus(String tenantId, Recall.Status status, int limit) {
        return jdbc.sql("SELECT * FROM pay_recall WHERE tenant_id = :t AND status = :s ORDER BY requested_at, recall_id LIMIT :n")
                .param("t", tenantId).param("s", status.name()).param("n", limit).query(JdbcRecallStore::map).list();
    }

    @Override
    public java.util.List<Due> claimDueSends(Instant now, Instant approvedBefore, Instant leaseUntil, int batch) {
        return jdbc.sql("""
                WITH due AS (
                    SELECT tenant_id, recall_id FROM pay_recall
                    WHERE status = 'APPROVED' AND send_stalled_at IS NULL
                      AND ((next_send_at IS NULL AND decided_at <= :before) OR next_send_at <= :now)
                    ORDER BY COALESCE(next_send_at, decided_at), tenant_id, recall_id
                    LIMIT :n FOR UPDATE SKIP LOCKED)
                UPDATE pay_recall r SET next_send_at = :lease FROM due
                WHERE r.tenant_id = due.tenant_id AND r.recall_id = due.recall_id
                RETURNING r.tenant_id, r.recall_id""")
                .param("before", ts(approvedBefore)).param("now", ts(now)).param("lease", ts(leaseUntil)).param("n", batch)
                .query((rs, n) -> new Due(rs.getString("tenant_id"), rs.getString("recall_id"))).list();
    }

    @Override
    public int recordSendFailure(String tenantId, String recallId) {
        return jdbc.sql("UPDATE pay_recall SET send_attempts = send_attempts + 1 WHERE tenant_id = :t AND recall_id = :id RETURNING send_attempts")
                .param("t", tenantId).param("id", recallId).query(Integer.class).single();
    }

    @Override
    public void scheduleNextSend(String tenantId, String recallId, Instant at) {
        jdbc.sql("UPDATE pay_recall SET next_send_at = :at WHERE tenant_id = :t AND recall_id = :id")
                .param("at", ts(at)).param("t", tenantId).param("id", recallId).update();
    }

    @Override
    public boolean markSendStalled(String tenantId, String recallId, Instant at) {
        return jdbc.sql("""
                UPDATE pay_recall SET send_stalled_at = :at, next_send_at = NULL
                WHERE tenant_id = :t AND recall_id = :id AND send_stalled_at IS NULL""")
                .param("at", ts(at)).param("t", tenantId).param("id", recallId).update() == 1;
    }

    @Override
    public void releaseLeases(java.util.List<Due> cases, Instant at) {
        for (Due d : cases) {
            jdbc.sql("""
                    UPDATE pay_recall SET next_send_at = :at
                    WHERE tenant_id = :t AND recall_id = :id AND status = 'APPROVED' AND send_stalled_at IS NULL""")
                    .param("at", ts(at)).param("t", d.tenantId()).param("id", d.recallId()).update();
        }
    }

    @Override
    public int countOpened(String tenantId, String partyId, Instant from, Instant to) {
        return jdbc.sql("""
                SELECT count(*) FROM pay_recall
                WHERE tenant_id = :t AND party_id = :p AND requested_at >= :from AND requested_at < :to""")
                .param("t", tenantId).param("p", partyId).param("from", ts(from)).param("to", ts(to)).query(Integer.class).single();
    }

    @Override
    public int lockAndCountOpened(String tenantId, String partyId, Instant from, Instant to) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:k, 0))").param("k", "recall-cap|" + tenantId + "|" + partyId)
                .query().singleRow();
        return jdbc.sql("""
                SELECT count(*) FROM pay_recall
                WHERE tenant_id = :t AND party_id = :p AND requested_at >= :from AND requested_at < :to""")
                .param("t", tenantId).param("p", partyId).param("from", ts(from)).param("to", ts(to)).query(Integer.class).single();
    }

    @Override
    public boolean useStepUp(String tenantId, String authorisationRef, String paymentId, Instant at) {
        return jdbc.sql("""
                INSERT INTO pay_step_up_use (tenant_id, authorisation_ref, payment_id, used_at)
                VALUES (:t, :ref, :id, :at) ON CONFLICT DO NOTHING""")
                .param("t", tenantId).param("ref", authorisationRef).param("id", paymentId).param("at", ts(at)).update() == 1;
    }

    @Override
    public void update(Recall r) {
        jdbc.sql("""
                UPDATE pay_recall SET status = :s, checker_id = :checker, decision_reason = :why, hub_recall_id = :hub,
                    refusal_code = :refusal, decided_at = :decided, sent_at = :sent, answered_at = :answered
                WHERE tenant_id = :t AND recall_id = :id""")
                .param("s", r.status().name()).param("checker", r.checkerId()).param("why", r.decisionReason())
                .param("hub", r.hubRecallId()).param("refusal", r.refusalCode()).param("decided", ts(r.decidedAt()))
                .param("sent", ts(r.sentAt())).param("answered", ts(r.answeredAt())).param("t", r.tenantId()).param("id", r.recallId())
                .update();
    }

    @Override
    public void audit(String tenantId, String recallId, String action, String actor, String detail, Instant at) {
        jdbc.sql("INSERT INTO pay_recall_audit (tenant_id, recall_id, action, actor, detail, at) VALUES (:t, :r, :a, :actor, :d, :at)")
                .param("t", tenantId).param("r", recallId).param("a", action).param("actor", actor).param("d", detail).param("at", ts(at))
                .update();
    }

    @Override
    public boolean firstSeenHubEvent(String tenantId, String eventId, String eventType, String paymentId) {
        return jdbc.sql("INSERT INTO pay_hub_inbox (tenant_id, event_id, event_type, payment_id) VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING")
                .params(tenantId, eventId, eventType, paymentId).update() == 1;
    }

    private static Recall map(ResultSet rs, int n) throws SQLException {
        return new Recall(rs.getString("tenant_id"), rs.getString("recall_id"), rs.getString("payment_id"), rs.getString("party_id"),
                rs.getString("reason"), rs.getString("iso_reason"), rs.getString("evidence"), Recall.Status.valueOf(rs.getString("status")),
                rs.getString("maker_id"), rs.getString("checker_id"), rs.getString("decision_reason"), rs.getString("hub_recall_id"),
                rs.getString("case_reference"), rs.getString("refusal_code"), instant(rs, "requested_at"), instant(rs, "decided_at"),
                instant(rs, "sent_at"), instant(rs, "answered_at"));
    }
}
