package com.horus.bap.payments.adapter.out.persistence;

import static com.horus.bap.payments.adapter.out.persistence.JdbcReturnStore.instant;
import static com.horus.bap.payments.adapter.out.persistence.JdbcReturnStore.ts;

import com.horus.bap.commons.web.Ulid;
import com.horus.bap.payments.application.port.out.HeldPaymentDecisionStore;
import com.horus.bap.payments.domain.model.HeldPaymentDecision;
import com.horus.bap.payments.domain.model.HeldPaymentDecision.Outcome;
import com.horus.bap.payments.domain.model.HeldPaymentDecision.Person;
import com.horus.bap.payments.domain.model.HeldPaymentDecision.Status;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** The decision and audit tables of V55. Every statement carries the tenant. */
public class JdbcHeldPaymentDecisionStore implements HeldPaymentDecisionStore {

    private final JdbcClient jdbc;
    private final TransactionTemplate own;

    public JdbcHeldPaymentDecisionStore(JdbcClient jdbc, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.own = new TransactionTemplate(transactions);
        this.own.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public boolean insert(HeldPaymentDecision d) {
        return jdbc.sql("""
                INSERT INTO pay_held_payment_decision (tenant_id, decision_id, payment_id, outcome, status, reason, proposed_by,
                    proposed_by_name, proposed_by_linked, proposed_at, held_at, hold_ends_at, version)
                VALUES (:t, :id, :p, :o, :s, :r, :pb, :pbn, :pl, :pa, :h, :e, :v)
                ON CONFLICT (tenant_id, payment_id) WHERE status = 'PENDING_APPROVAL' DO NOTHING""")
                .param("t", d.tenantId()).param("id", d.decisionId()).param("p", d.paymentId()).param("o", d.outcome().name())
                .param("s", d.status().name()).param("r", d.reason()).param("pb", d.proposedBy().id()).param("pbn", d.proposedBy().name())
                .param("pl", String.join(",", new TreeSet<>(d.proposedByLinked()))).param("pa", ts(d.proposedAt())).param("h", ts(d.heldAt())).param("e", ts(d.holdEndsAt())).param("v", d.version())
                .update() == 1;
    }

    @Override
    public Optional<HeldPaymentDecision> find(String tenantId, String decisionId) {
        return jdbc.sql("SELECT * FROM pay_held_payment_decision WHERE tenant_id = :t AND decision_id = :id")
                .param("t", tenantId).param("id", decisionId).query(JdbcHeldPaymentDecisionStore::map).optional();
    }

    @Override
    public Optional<HeldPaymentDecision> findForUpdate(String tenantId, String decisionId) {
        return jdbc.sql("SELECT * FROM pay_held_payment_decision WHERE tenant_id = :t AND decision_id = :id FOR UPDATE")
                .param("t", tenantId).param("id", decisionId).query(JdbcHeldPaymentDecisionStore::map).optional();
    }

    @Override
    public Optional<HeldPaymentDecision> findWaitingForUpdate(String tenantId, String paymentId) {
        return jdbc.sql("""
                SELECT * FROM pay_held_payment_decision WHERE tenant_id = :t AND payment_id = :p AND status = 'PENDING_APPROVAL' FOR UPDATE""")
                .param("t", tenantId).param("p", paymentId).query(JdbcHeldPaymentDecisionStore::map).optional();
    }

    @Override
    public boolean update(HeldPaymentDecision d) {
        Person by = d.decidedBy();
        return jdbc.sql("""
                UPDATE pay_held_payment_decision SET status = :s, decided_by = :db, decided_by_name = :dbn, decided_at = :da,
                    decision_reason = :dr, version = :v
                WHERE tenant_id = :t AND decision_id = :id AND version = :before""")
                .param("s", d.status().name()).param("db", by == null ? null : by.id()).param("dbn", by == null ? null : by.name())
                .param("da", ts(d.decidedAt())).param("dr", d.decisionReason()).param("v", d.version()).param("t", d.tenantId())
                .param("id", d.decisionId()).param("before", d.version() - 1).update() == 1;
    }

    @Override
    public List<HeldPaymentDecision> list(String tenantId, Status status, String paymentId, Instant beforeAt, String beforeId, int limit) {
        return jdbc.sql("""
                SELECT * FROM pay_held_payment_decision
                 WHERE tenant_id = :t AND (CAST(:s AS text) IS NULL OR status = :s) AND (CAST(:p AS text) IS NULL OR payment_id = :p)
                   AND (CAST(:at AS timestamptz) IS NULL OR (proposed_at, decision_id) < (CAST(:at AS timestamptz), :aid))
                 ORDER BY proposed_at DESC, decision_id DESC LIMIT :n""")
                .param("t", tenantId).param("s", status == null ? null : status.name()).param("p", paymentId).param("at", ts(beforeAt))
                .param("aid", beforeId).param("n", limit).query(JdbcHeldPaymentDecisionStore::map).list();
    }

    /** The creditors that are paid by a lookup are the ones the submission checks: PROXY, and OVERSEAS when it names a lookup. */
    @Override
    public Map<String, NameCheck> nameChecks(String tenantId, Collection<String> paymentIds) {
        Map<String, NameCheck> checks = new HashMap<>();
        if (!paymentIds.isEmpty()) {
            jdbc.sql("""
                    SELECT o.payment_id, o.payment_type, o.party_id AS order_party, o.creditor->>'kind' AS creditor_kind, l.*
                      FROM pay_order o
                    JOIN pay_proxy_lookup l ON l.tenant_id = o.tenant_id AND l.lookup_id = o.creditor->>'proxyLookupId'
                    WHERE o.tenant_id = :t AND o.payment_id IN (:ids) AND o.creditor->>'kind' IN ('PROXY', 'OVERSEAS')""")
                    .param("t", tenantId).param("ids", paymentIds)
                    .query(rs -> {
                        checks.put(rs.getString("payment_id"), new NameCheck(rs.getString("payment_type"), rs.getString("creditor_kind"),
                                rs.getString("order_party"), JdbcProxyLookupStore.map(rs, 0)));
                    });
        }
        return checks;
    }

    @Override
    public void audit(HeldPaymentDecision d, Person actor, String actorRole, String detail, Instant at) {
        Person by = d.decidedBy();
        jdbc.sql("""
                INSERT INTO pay_held_payment_audit (tenant_id, audit_id, decision_id, payment_id, action, outcome, actor, actor_name, actor_role,
                    proposed_by, proposed_by_name, decided_by, decided_by_name, detail, at)
                VALUES (:t, :id, :d, :p, :a, :o, :ac, :an, :ar, :pb, :pbn, :db, :dbn, :det, :at)""")
                .param("t", d.tenantId()).param("id", Ulid.prefixed("hpa")).param("d", d.decisionId()).param("p", d.paymentId())
                .param("a", d.isPending() ? "PROPOSED" : d.status().name()).param("o", d.outcome().name()).param("ac", actor.id())
                .param("an", actor.name()).param("ar", actorRole).param("pb", d.proposedBy().id()).param("pbn", d.proposedBy().name())
                .param("db", by == null ? null : by.id()).param("dbn", by == null ? null : by.name()).param("det", detail).param("at", ts(at))
                .update();
    }

    @Override
    public void refused(String tenantId, String paymentId, String decisionId, String outcome, Person actor, String actorRole, String step,
                        String code) {
        own.executeWithoutResult(status -> jdbc.sql("""
                INSERT INTO pay_held_payment_audit (tenant_id, audit_id, decision_id, payment_id, action, step, outcome, actor, actor_name,
                    actor_role, detail, at)
                VALUES (:t, :id, :d, :p, 'REFUSED', :st, :o, :ac, :an, :ar, :det, clock_timestamp())""")
                .param("t", tenantId).param("id", Ulid.prefixed("hpa")).param("d", decisionId).param("p", paymentId).param("st", step)
                .param("o", outcome).param("ac", actor.id()).param("an", actor.name()).param("ar", actorRole).param("det", code).update());
    }

    private static Set<String> linked(String stored) {
        return stored == null || stored.isEmpty() ? Set.of() : Set.copyOf(Arrays.asList(stored.split(",")));
    }

    private static HeldPaymentDecision map(ResultSet rs, int row) throws SQLException {
        String decidedBy = rs.getString("decided_by");
        return new HeldPaymentDecision(rs.getString("tenant_id"), rs.getString("decision_id"), rs.getString("payment_id"),
                Outcome.valueOf(rs.getString("outcome")), Status.valueOf(rs.getString("status")), rs.getString("reason"),
                new Person(rs.getString("proposed_by"), rs.getString("proposed_by_name")), linked(rs.getString("proposed_by_linked")),
                instant(rs, "proposed_at"),
                decidedBy == null ? null : new Person(decidedBy, rs.getString("decided_by_name")), instant(rs, "decided_at"),
                rs.getString("decision_reason"), instant(rs, "held_at"), instant(rs, "hold_ends_at"), rs.getLong("version"));
    }
}
