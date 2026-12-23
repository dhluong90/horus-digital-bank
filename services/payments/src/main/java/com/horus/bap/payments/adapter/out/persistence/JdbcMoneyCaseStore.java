package com.horus.bap.payments.adapter.out.persistence;

import static com.horus.bap.payments.adapter.out.persistence.JdbcReturnStore.instant;
import static com.horus.bap.payments.adapter.out.persistence.JdbcReturnStore.ts;

import com.horus.bap.payments.application.port.out.MoneyCaseStore;
import com.horus.bap.payments.domain.model.ops.MoneyCase;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Money cases (V47): one per source and source reference. */
public class JdbcMoneyCaseStore implements MoneyCaseStore {

    private final JdbcClient jdbc;

    public JdbcMoneyCaseStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Stored insertOnce(MoneyCase c) {
        int n = jdbc.sql("""
                INSERT INTO pay_money_case (tenant_id, money_case_id, source, source_ref, payment_id, hub_reference, currency, amount_minor, owner,
                    finance_involved, due_at, security_raised, note, raised_by, raised_by_name, created_at)
                VALUES (:t, :id, :src, :ref, :p, :hr, :ccy, :amt, :o, :f, :due, :sec, :note, :by, :byn, :at)
                ON CONFLICT (tenant_id, source, source_ref) DO NOTHING""")
                .param("t", c.tenantId()).param("id", c.moneyCaseId()).param("src", c.source().name()).param("ref", c.sourceRef())
                .param("p", c.paymentId()).param("hr", c.hubReference()).param("ccy", c.currency()).param("amt", c.amountMinor())
                .param("o", c.owner()).param("f", c.financeInvolved()).param("due", ts(c.dueAt())).param("sec", c.securityRaised())
                .param("note", c.note()).param("by", c.raisedBy()).param("byn", c.raisedByName()).param("at", ts(c.createdAt())).update();
        return new Stored(findBySource(c.tenantId(), c.source(), c.sourceRef()).orElseThrow(), n == 1);
    }

    @Override
    public void audit(String tenantId, String action, String subjectId, String actor, String actorName, String actorRole, String detail, Instant at) {
        jdbc.sql("""
                INSERT INTO pay_recon_audit (tenant_id, audit_id, action, subject_id, actor, actor_name, actor_role, detail, at)
                VALUES (:t, :id, :a, :s, :ac, :an, :ar, :d, :at)""")
                .param("t", tenantId).param("id", com.horus.bap.commons.web.Ulid.prefixed("rca")).param("a", action).param("s", subjectId)
                .param("ac", actor).param("an", actorName).param("ar", actorRole).param("d", detail).param("at", ts(at)).update();
    }

    @Override
    public Optional<MoneyCase> findBySource(String tenantId, MoneyCase.Source source, String sourceRef) {
        return jdbc.sql("SELECT * FROM pay_money_case WHERE tenant_id = :t AND source = :s AND source_ref = :r")
                .param("t", tenantId).param("s", source.name()).param("r", sourceRef).query(JdbcMoneyCaseStore::map).optional();
    }

    @Override
    public List<MoneyCase> list(String tenantId, Instant afterAt, String afterId, int limit) {
        return jdbc.sql("""
                SELECT * FROM pay_money_case WHERE tenant_id = :t
                  AND (CAST(:at AS timestamptz) IS NULL OR (created_at, money_case_id) < (CAST(:at AS timestamptz), :aid))
                ORDER BY created_at DESC, money_case_id DESC LIMIT :n""")
                .param("t", tenantId).param("at", ts(afterAt)).param("aid", afterId).param("n", limit).query(JdbcMoneyCaseStore::map).list();
    }

    private static MoneyCase map(ResultSet rs, int n) throws SQLException {
        long amt = rs.getLong("amount_minor");
        Long amount = rs.wasNull() ? null : amt;
        return new MoneyCase(rs.getString("tenant_id"), rs.getString("money_case_id"), MoneyCase.Source.valueOf(rs.getString("source")),
                rs.getString("source_ref"), rs.getString("payment_id"), rs.getString("hub_reference"), rs.getString("currency"), amount,
                rs.getString("owner"), rs.getBoolean("finance_involved"), instant(rs, "due_at"), rs.getBoolean("security_raised"),
                rs.getString("note"), rs.getString("raised_by"), rs.getString("raised_by_name"), instant(rs, "created_at"));
    }
}
