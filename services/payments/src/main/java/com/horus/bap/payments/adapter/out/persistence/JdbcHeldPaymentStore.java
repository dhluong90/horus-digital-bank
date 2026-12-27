package com.horus.bap.payments.adapter.out.persistence;

import static com.horus.bap.payments.adapter.out.persistence.JdbcReturnStore.instant;
import static com.horus.bap.payments.adapter.out.persistence.JdbcReturnStore.ts;

import com.horus.bap.commons.web.Ulid;
import com.horus.bap.payments.application.port.out.HeldPaymentStore;
import com.horus.bap.payments.domain.model.HeldPaymentDecision;
import com.horus.bap.payments.domain.model.HeldPaymentDecision.Hold;
import com.horus.bap.payments.domain.model.HeldPaymentDecision.Outcome;
import com.horus.bap.payments.domain.model.HeldPaymentDecision.Person;
import com.horus.bap.payments.domain.model.HeldPaymentDecision.Status;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Arrays;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** The hold, decision and audit tables of V54. Every statement carries the tenant. */
public class JdbcHeldPaymentStore implements HeldPaymentStore {

    private final JdbcClient jdbc;
    private final TransactionTemplate own;

    public JdbcHeldPaymentStore(JdbcClient jdbc, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.own = new TransactionTemplate(transactions);
        this.own.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public Instant now() {
        return jdbc.sql("SELECT clock_timestamp()").query((rs, n) -> rs.getTimestamp(1).toInstant()).single();
    }

    @Override
    public void saveHold(String tenantId, String paymentId, Hold hold) {
        jdbc.sql("""
                INSERT INTO pay_held_payment (tenant_id, payment_id, held_at, ends_at) VALUES (:t, :p, :h, :e)
                ON CONFLICT (tenant_id, payment_id) DO UPDATE SET held_at = EXCLUDED.held_at, ends_at = EXCLUDED.ends_at""")
                .param("t", tenantId).param("p", paymentId).param("h", ts(hold.heldAt())).param("e", ts(hold.endsAt())).update();
    }

    @Override
    public Optional<Hold> findHold(String tenantId, String paymentId) {
        return jdbc.sql("SELECT held_at, ends_at FROM pay_held_payment WHERE tenant_id = :t AND payment_id = :p")
                .param("t", tenantId).param("p", paymentId)
                .query((rs, n) -> new Hold(instant(rs, "held_at"), instant(rs, "ends_at"))).optional();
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
                .param("t", tenantId).param("id", decisionId).query(JdbcHeldPaymentStore::map).optional();
    }

    @Override
    public Optional<HeldPaymentDecision> findForUpdate(String tenantId, String decisionId) {
        return jdbc.sql("SELECT * FROM pay_held_payment_decision WHERE tenant_id = :t AND decision_id = :id FOR UPDATE")
                .param("t", tenantId).param("id", decisionId).query(JdbcHeldPaymentStore::map).optional();
    }

    @Override
    public Optional<HeldPaymentDecision> findWaitingForUpdate(String tenantId, String paymentId) {
        return jdbc.sql("""
                SELECT * FROM pay_held_payment_decision WHERE tenant_id = :t AND payment_id = :p AND status = 'PENDING_APPROVAL' FOR UPDATE""")
                .param("t", tenantId).param("p", paymentId).query(JdbcHeldPaymentStore::map).optional();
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
                .param("aid", beforeId).param("n", limit).query(JdbcHeldPaymentStore::map).list();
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
