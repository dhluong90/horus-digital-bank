package com.horus.bap.payments.adapter.out.persistence;

import static com.horus.bap.payments.adapter.out.persistence.JdbcReturnStore.instant;
import static com.horus.bap.payments.adapter.out.persistence.JdbcReturnStore.ts;

import com.horus.bap.commons.web.Ulid;
import com.horus.bap.payments.application.port.in.TraceUseCase;
import com.horus.bap.payments.application.port.out.TraceStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Search and trace reads over the order and its trails (V46). Every statement carries the tenant. */
public class JdbcTraceStore implements TraceStore {

    // The payee's name here serves the unmasked evidence export only: the checked name, or for a bill only the
    // biller's own name, never one sent with the validation. Search and trace name the payee through
    // MaskedPayees, and the export falls back to that when no checked name is stored, so a typed name never leaves in full.
    private static final String ORDER = """
            SELECT o.payment_id, o.payment_type, o.party_id, o.status, o.currency, o.amount_minor, o.end_to_end_id, o.uetr, o.hub_reference,
                   o.hub_status, o.debtor_name,
                   CASE WHEN o.creditor->>'kind' = 'BILLER' THEN o.creditor->>'name' ELSE o.creditor_display_name END AS creditor_display_name,
                   o.created_at, o.submitted_at, o.status_at, o.reason_code,
                   o.submission_state,
                   (SELECT r.case_id FROM pay_repair_case r WHERE r.tenant_id = o.tenant_id AND r.payment_id = o.payment_id
                     ORDER BY (r.status <> 'DONE') DESC, r.opened_at DESC LIMIT 1) AS repair_case_id
            FROM pay_order o""";

    private final JdbcClient jdbc;

    public JdbcTraceStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<OrderRow> search(String tenantId, TraceUseCase.SearchQuery q, Instant afterAt, String afterId, int limit) {
        String ref = q.reference() == null || q.reference().isBlank() ? null : q.reference().strip();
        return jdbc.sql(ORDER + " " + """
                 WHERE o.tenant_id = :t
                   AND (CAST(:party AS text) IS NULL OR o.party_id = :party)
                   AND (CAST(:ref AS text) IS NULL OR o.payment_id = :ref OR o.end_to_end_id = :ref OR o.uetr = :ref OR o.hub_reference = :ref)
                   AND (CAST(:amt AS bigint) IS NULL OR o.amount_minor = :amt)
                   AND (CAST(:ccy AS text) IS NULL OR o.currency = :ccy)
                   AND (CAST(:from AS timestamptz) IS NULL OR o.created_at >= CAST(:from AS timestamptz))
                   AND (CAST(:to AS timestamptz) IS NULL OR o.created_at < CAST(:to AS timestamptz))
                   AND (CAST(:status AS text) IS NULL OR o.status = :status)
                   AND (CAST(:at AS timestamptz) IS NULL OR (o.created_at, o.payment_id) < (CAST(:at AS timestamptz), :aid))
                 ORDER BY o.created_at DESC, o.payment_id DESC LIMIT :n""")
                .param("t", tenantId).param("party", q.partyId()).param("ref", ref).param("amt", q.amountMinor()).param("ccy", q.currency())
                .param("from", ts(q.from())).param("to", ts(q.to())).param("status", q.status()).param("at", ts(afterAt))
                .param("aid", afterId).param("n", limit).query(JdbcTraceStore::order).list();
    }

    @Override
    public Optional<OrderRow> order(String tenantId, String paymentId) {
        return jdbc.sql(ORDER + " WHERE o.tenant_id = :t AND o.payment_id = :p").param("t", tenantId).param("p", paymentId)
                .query(JdbcTraceStore::order).optional();
    }

    @Override
    public List<OrderEvent> orderEvents(String tenantId, String paymentId) {
        return jdbc.sql("""
                SELECT event_type, created_at, payload -> 'data' ->> 'status' AS status, payload -> 'data' ->> 'previousStatus' AS previous,
                       payload -> 'data' ->> 'reasonCode' AS reason, payload -> 'data' ->> 'hubStatus' AS hub_status,
                       payload -> 'data' ->> 'hubReference' AS hub_reference
                FROM pay_outbox WHERE tenant_id = :t AND event_key = :k AND event_type LIKE 'payments.order.%.v2' ORDER BY seq""")
                .param("t", tenantId).param("k", tenantId + ":" + paymentId)
                .query((rs, n) -> new OrderEvent(rs.getString("event_type"), instant(rs, "created_at"), rs.getString("status"),
                        rs.getString("previous"), rs.getString("reason"), rs.getString("hub_status"), rs.getString("hub_reference"))).list();
    }

    @Override
    public List<HubInboxRow> hubInbox(String tenantId, String paymentId) {
        return jdbc.sql("SELECT event_type, received_at FROM pay_hub_inbox WHERE tenant_id = :t AND payment_id = :p ORDER BY received_at, event_id")
                .param("t", tenantId).param("p", paymentId)
                .query((rs, n) -> new HubInboxRow(rs.getString("event_type"), instant(rs, "received_at"))).list();
    }

    @Override
    public List<TraceUseCase.RuleDecision> decisions(String tenantId, String paymentId) {
        return jdbc.sql("SELECT * FROM pay_rule_decision WHERE tenant_id = :t AND payment_id = :p ORDER BY decided_at, decision_id")
                .param("t", tenantId).param("p", paymentId)
                .query((rs, n) -> new TraceUseCase.RuleDecision(tenantId, paymentId, rs.getString("decision_key"), rs.getString("stage"),
                        rs.getString("rule_set"), rs.getInt("rule_set_version"), rs.getString("rule_id"), rs.getString("outcome"),
                        rs.getString("summary"), instant(rs, "published_at"), instant(rs, "decided_at"))).list();
    }

    @Override
    public List<AuditRow> audit(String tenantId, String paymentId) {
        return jdbc.sql("""
                SELECT 'repair' AS source, action, actor_name AS actor, actor_role AS role, detail, at FROM pay_repair_audit
                  WHERE tenant_id = :t AND payment_id = :p
                UNION ALL
                SELECT 'callback-hold', action, actor, NULL, detail, at FROM pay_callback_hold_audit WHERE tenant_id = :t AND payment_id = :p
                UNION ALL
                SELECT 'recall', a.action, a.actor, NULL, a.detail, a.at FROM pay_recall_audit a
                  JOIN pay_recall r ON r.tenant_id = a.tenant_id AND r.recall_id = a.recall_id
                  WHERE a.tenant_id = :t AND r.payment_id = :p
                UNION ALL
                SELECT 'ops', action, actor_name, actor_role, reason, at FROM pay_ops_audit WHERE tenant_id = :t AND payment_id = :p
                UNION ALL
                -- No reason here: a viewer reads the trace, and the decision routes keep the operators' reason from viewers.
                SELECT 'held-decision', action || ' ' || outcome, actor_name, actor_role, NULL, at FROM pay_held_payment_audit
                  WHERE tenant_id = :t AND payment_id = :p AND action <> 'REFUSED'
                ORDER BY at""")
                .param("t", tenantId).param("p", paymentId)
                .query((rs, n) -> new AuditRow(rs.getString("source"), rs.getString("action"), rs.getString("actor"), rs.getString("role"),
                        rs.getString("detail"), instant(rs, "at"))).list();
    }

    @Override
    public boolean insertDecision(TraceUseCase.RuleDecision d, String decisionId) {
        return jdbc.sql("""
                INSERT INTO pay_rule_decision (tenant_id, decision_id, payment_id, decision_key, stage, rule_set, rule_set_version, rule_id,
                    outcome, summary, published_at, decided_at)
                VALUES (:t, :id, :p, :k, :st, :rs, :v, :r, :o, :s, :pub, :at) ON CONFLICT DO NOTHING""")
                .param("t", d.tenantId()).param("id", decisionId).param("p", d.paymentId()).param("k", d.decisionKey()).param("st", d.stage())
                .param("rs", d.ruleSet()).param("v", d.ruleSetVersion()).param("r", d.ruleId()).param("o", d.outcome())
                .param("s", d.summary()).param("pub", ts(d.publishedAt())).param("at", ts(d.decidedAt())).update() == 1;
    }

    @Override
    public boolean orderExists(String tenantId, String paymentId) {
        return jdbc.sql("SELECT count(*) FROM pay_order WHERE tenant_id = :t AND payment_id = :p").param("t", tenantId).param("p", paymentId)
                .query(Integer.class).single() > 0;
    }

    @Override
    public void opsAudit(String tenantId, String action, String paymentId, String actor, String actorName, String actorRole, String reason,
                         boolean unmasked, String fingerprint, Instant at) {
        jdbc.sql("""
                INSERT INTO pay_ops_audit (tenant_id, audit_id, action, payment_id, actor, actor_name, actor_role, reason, unmasked, fingerprint, at)
                VALUES (:t, :id, :a, :p, :ac, :an, :ar, :r, :u, :f, :at)""")
                .param("t", tenantId).param("id", Ulid.prefixed("oau")).param("a", action).param("p", paymentId).param("ac", actor)
                .param("an", actorName).param("ar", actorRole).param("r", reason).param("u", unmasked).param("f", fingerprint)
                .param("at", ts(at)).update();
    }

    private static OrderRow order(ResultSet rs, int n) throws SQLException {
        return new OrderRow(rs.getString("payment_id"), rs.getString("payment_type"), rs.getString("party_id"), rs.getString("status"),
                rs.getString("currency"), rs.getLong("amount_minor"), rs.getString("end_to_end_id"), rs.getString("uetr"),
                rs.getString("hub_reference"), rs.getString("hub_status"), rs.getString("debtor_name"), rs.getString("creditor_display_name"),
                instant(rs, "created_at"), instant(rs, "submitted_at"), instant(rs, "status_at"), rs.getString("reason_code"),
                rs.getString("submission_state"), rs.getString("repair_case_id"));
    }
}
