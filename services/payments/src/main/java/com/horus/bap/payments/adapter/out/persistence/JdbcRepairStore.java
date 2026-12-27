package com.horus.bap.payments.adapter.out.persistence;

import static com.horus.bap.payments.adapter.out.persistence.JdbcReturnStore.instant;
import static com.horus.bap.payments.adapter.out.persistence.JdbcReturnStore.ts;

import com.horus.bap.commons.web.Ulid;
import com.horus.bap.payments.application.port.in.RepairUseCase.AuditLine;
import com.horus.bap.payments.application.port.out.RepairStore;
import com.horus.bap.payments.domain.model.ops.HubCheck;
import com.horus.bap.payments.domain.model.ops.RepairCase;
import com.horus.bap.payments.domain.model.v2.HubStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The repair queue tables (V45). Every statement carries the tenant. */
public class JdbcRepairStore implements RepairStore {

    private static final String COLUMNS = """
            tenant_id, case_id, payment_id, kind, reason_code, reason_text, status, currency, amount_minor, opened_at, claimed_by,
            claimed_by_name, claimed_at, lease_until, prepared_action, prepared_by, prepared_by_name, prepared_at, prepared_reason_code,
            prepared_note, prepared_check_id, decided_by, decided_by_name, decided_at, outcome, reject_count, last_reject_reason,
            last_rejected_by, last_rejected_at, flagged_for_supervisor, version""";

    private final JdbcClient jdbc;

    public JdbcRepairStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insert(RepairCase c) {
        return jdbc.sql("""
                INSERT INTO pay_repair_case (tenant_id, case_id, payment_id, kind, reason_code, reason_text, status, currency, amount_minor, opened_at)
                VALUES (:t, :id, :p, :k, :rc, :rt, :s, :ccy, :amt, :at) ON CONFLICT DO NOTHING""")
                .param("t", c.tenantId()).param("id", c.caseId()).param("p", c.paymentId()).param("k", c.kind())
                .param("rc", c.reasonCode() == null ? "UNSPECIFIED" : c.reasonCode()).param("rt", c.reasonText()).param("s", c.status().name())
                .param("ccy", c.currency()).param("amt", c.amountMinor()).param("at", ts(c.openedAt())).update() == 1;
    }

    @Override
    public Optional<RepairCase> find(String tenantId, String caseId) {
        return one("SELECT " + COLUMNS + " FROM pay_repair_case WHERE tenant_id = :t AND case_id = :id", tenantId, "id", caseId);
    }

    @Override
    public Optional<RepairCase> findForUpdate(String tenantId, String caseId) {
        return one("SELECT " + COLUMNS + " FROM pay_repair_case WHERE tenant_id = :t AND case_id = :id FOR UPDATE", tenantId, "id", caseId);
    }

    @Override
    public Optional<RepairCase> findNotDoneForPayment(String tenantId, String paymentId) {
        return one("SELECT " + COLUMNS + " FROM pay_repair_case WHERE tenant_id = :t AND payment_id = :id AND status <> 'DONE'", tenantId, "id", paymentId);
    }

    @Override
    public Optional<RepairCase> findNotDoneForPaymentForUpdate(String tenantId, String paymentId) {
        return one("SELECT " + COLUMNS + " FROM pay_repair_case WHERE tenant_id = :t AND payment_id = :id AND status <> 'DONE' FOR UPDATE",
                tenantId, "id", paymentId);
    }

    private Optional<RepairCase> one(String sql, String tenantId, String name, String value) {
        return jdbc.sql(sql).param("t", tenantId).param(name, value).query(JdbcRepairStore::map).optional();
    }

    @Override
    public RepairCase update(RepairCase c) {
        return jdbc.sql("""
                UPDATE pay_repair_case SET status = :s, claimed_by = :cb, claimed_by_name = :cbn, claimed_at = :ca, lease_until = :lu,
                    prepared_action = :pa, prepared_by = :pb, prepared_by_name = :pbn, prepared_at = :pat, prepared_reason_code = :prc,
                    prepared_note = :pn, prepared_check_id = :pc, decided_by = :db, decided_by_name = :dbn, decided_at = :dat, outcome = :o,
                    reject_count = :rc, last_reject_reason = :lrr, last_rejected_by = :lrb, last_rejected_at = :lra,
                    flagged_for_supervisor = :f, version = version + 1
                WHERE tenant_id = :t AND case_id = :id
                RETURNING """ + " " + COLUMNS)
                .param("t", c.tenantId()).param("id", c.caseId()).param("s", c.status().name()).param("cb", c.claimedBy())
                .param("cbn", c.claimedByName()).param("ca", ts(c.claimedAt())).param("lu", ts(c.leaseUntil()))
                .param("pa", c.preparedAction() == null ? null : c.preparedAction().name()).param("pb", c.preparedBy())
                .param("pbn", c.preparedByName()).param("pat", ts(c.preparedAt())).param("prc", c.preparedReasonCode())
                .param("pn", c.preparedNote()).param("pc", c.preparedCheckId()).param("db", c.decidedBy()).param("dbn", c.decidedByName())
                .param("dat", ts(c.decidedAt())).param("o", c.outcome() == null ? null : c.outcome().name()).param("rc", c.rejectCount())
                .param("lrr", c.lastRejectReason()).param("lrb", c.lastRejectedBy()).param("lra", ts(c.lastRejectedAt()))
                .param("f", c.flaggedForSupervisor()).query(JdbcRepairStore::map).single();
    }

    @Override
    public List<RepairCase> list(String tenantId, RepairCase.Status status, String kind, Instant afterAt, String afterId, int limit) {
        return jdbc.sql("SELECT " + COLUMNS + " " + """
                 FROM pay_repair_case WHERE tenant_id = :t AND (CAST(:s AS text) IS NULL OR status = :s)
                  AND (CAST(:k AS text) IS NULL OR kind = :k)
                  AND (CAST(:at AS timestamptz) IS NULL OR (opened_at, case_id) > (CAST(:at AS timestamptz), :aid))
                 ORDER BY opened_at, case_id LIMIT :n""")
                .param("t", tenantId).param("s", status == null ? null : status.name()).param("k", kind).param("at", ts(afterAt))
                .param("aid", afterId).param("n", limit).query(JdbcRepairStore::map).list();
    }

    @Override
    public void insertCheck(HubCheck c) {
        jdbc.sql("""
                INSERT INTO pay_repair_hub_check (tenant_id, check_id, case_id, payment_id, hub_status, hub_reference, hub_status_at,
                    submission_seen, final_status, reason_code, iso_reason_code, checked_at, checked_by, source)
                VALUES (:t, :id, :c, :p, :hs, :hr, :hsa, :ss, :fs, :rc, :irc, :at, :by, :src)""")
                .param("t", c.tenantId()).param("id", c.checkId()).param("c", c.caseId()).param("p", c.paymentId())
                .param("hs", c.hubStatus().name()).param("hr", c.hubReference()).param("hsa", ts(c.hubStatusAt()))
                .param("ss", c.submissionSeen()).param("fs", c.finalStatus()).param("rc", c.reasonCode()).param("irc", c.isoReasonCode())
                .param("at", ts(c.checkedAt())).param("by", c.checkedBy()).param("src", c.source().name()).update();
    }

    @Override
    public Optional<HubCheck> latestCheck(String tenantId, String caseId) {
        return jdbc.sql("SELECT * FROM pay_repair_hub_check WHERE tenant_id = :t AND case_id = :c ORDER BY checked_at DESC, check_id DESC LIMIT 1")
                .param("t", tenantId).param("c", caseId).query(JdbcRepairStore::mapCheck).optional();
    }

    @Override
    public Optional<HubCheck> findCheck(String tenantId, String checkId) {
        return jdbc.sql("SELECT * FROM pay_repair_hub_check WHERE tenant_id = :t AND check_id = :id")
                .param("t", tenantId).param("id", checkId).query(JdbcRepairStore::mapCheck).optional();
    }

    @Override
    public List<HubCheck> checks(String tenantId, String caseId) {
        return jdbc.sql("SELECT * FROM pay_repair_hub_check WHERE tenant_id = :t AND case_id = :c ORDER BY checked_at, check_id")
                .param("t", tenantId).param("c", caseId).query(JdbcRepairStore::mapCheck).list();
    }

    @Override
    public void audit(String tenantId, String caseId, String paymentId, String action, String actor, String actorName, String actorRole,
                      String otherActor, String otherName, String detail, Instant at) {
        jdbc.sql("""
                INSERT INTO pay_repair_audit (tenant_id, audit_id, case_id, payment_id, action, actor, actor_name, actor_role, other_actor,
                    other_name, detail, at) VALUES (:t, :id, :c, :p, :a, :ac, :an, :ar, :oa, :on, :d, :at)""")
                .param("t", tenantId).param("id", Ulid.prefixed("rau")).param("c", caseId).param("p", paymentId).param("a", action)
                .param("ac", actor).param("an", actorName).param("ar", actorRole).param("oa", otherActor).param("on", otherName)
                .param("d", detail).param("at", ts(at)).update();
    }

    @Override
    public List<AuditLine> audit(String tenantId, String caseId) {
        return jdbc.sql("SELECT * FROM pay_repair_audit WHERE tenant_id = :t AND case_id = :c ORDER BY at, audit_id")
                .param("t", tenantId).param("c", caseId)
                .query((rs, n) -> new AuditLine(rs.getString("action"), rs.getString("actor"), rs.getString("actor_name"),
                        rs.getString("actor_role"), rs.getString("other_actor"), rs.getString("other_name"), rs.getString("detail"),
                        instant(rs, "at"))).list();
    }

    @Override
    public Instant now() {
        return jdbc.sql("SELECT clock_timestamp()").query((rs, n) -> rs.getTimestamp(1).toInstant()).single();
    }

    private static RepairCase map(ResultSet rs, int n) throws SQLException {
        String action = rs.getString("prepared_action");
        String outcome = rs.getString("outcome");
        return new RepairCase(rs.getString("tenant_id"), rs.getString("case_id"), rs.getString("payment_id"), rs.getString("kind"),
                rs.getString("reason_code"), rs.getString("reason_text"), RepairCase.Status.valueOf(rs.getString("status")),
                rs.getString("currency"), rs.getLong("amount_minor"), instant(rs, "opened_at"), rs.getString("claimed_by"),
                rs.getString("claimed_by_name"), instant(rs, "claimed_at"), instant(rs, "lease_until"),
                action == null ? null : RepairCase.Action.valueOf(action), rs.getString("prepared_by"), rs.getString("prepared_by_name"),
                instant(rs, "prepared_at"), rs.getString("prepared_reason_code"), rs.getString("prepared_note"),
                rs.getString("prepared_check_id"), rs.getString("decided_by"), rs.getString("decided_by_name"), instant(rs, "decided_at"),
                outcome == null ? null : RepairCase.Outcome.valueOf(outcome), rs.getInt("reject_count"), rs.getString("last_reject_reason"),
                rs.getString("last_rejected_by"), instant(rs, "last_rejected_at"), rs.getBoolean("flagged_for_supervisor"), rs.getLong("version"));
    }

    private static HubCheck mapCheck(ResultSet rs, int n) throws SQLException {
        return new HubCheck(rs.getString("tenant_id"), rs.getString("check_id"), rs.getString("case_id"), rs.getString("payment_id"),
                HubStatus.valueOf(rs.getString("hub_status")), rs.getString("hub_reference"), instant(rs, "hub_status_at"),
                rs.getBoolean("submission_seen"), rs.getBoolean("final_status"), rs.getString("reason_code"), rs.getString("iso_reason_code"),
                instant(rs, "checked_at"), rs.getString("checked_by"), HubCheck.Source.valueOf(rs.getString("source")));
    }
}
