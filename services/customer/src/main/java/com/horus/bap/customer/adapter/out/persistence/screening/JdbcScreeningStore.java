package com.horus.bap.customer.adapter.out.persistence.screening;

import com.horus.bap.customer.application.port.out.screening.ScreeningStore;
import com.horus.bap.customer.domain.screening.Action;
import com.horus.bap.customer.domain.screening.CaseStatus;
import com.horus.bap.customer.domain.screening.ControlChange;
import com.horus.bap.customer.domain.screening.Hold;
import com.horus.bap.customer.domain.screening.HoldKind;
import com.horus.bap.customer.domain.screening.HitClass;
import com.horus.bap.customer.domain.screening.Projection;
import com.horus.bap.customer.domain.screening.ScreeningCase;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** Every statement filters on tenant_id. The party flags are derived by the database from the holds; writeProjection restates them. */
public class JdbcScreeningStore implements ScreeningStore {

    private static final TypeReference<Map<String, String>> VERSIONS = new TypeReference<>() {
    };

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public JdbcScreeningStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Optional<String> lockParty(String tenantId, String partyId) {
        return jdbc.sql("SELECT lifecycle_status FROM cus_party WHERE tenant_id = ? AND party_id = ? FOR UPDATE")
                .params(tenantId, partyId).query(String.class).optional();
    }

    @Override
    public Optional<ScreeningCase> findLiveCase(String tenantId, String partyId, String listId, String entryId) {
        return jdbc.sql("SELECT *, list_versions::text AS lv FROM cus_screening_case WHERE tenant_id = ? AND party_id = ? AND list_id = ? "
                        + "AND entry_id = ? AND status <> 'CLOSED'")
                .params(tenantId, partyId, listId, entryId).query(this::mapCase).optional();
    }

    @Override
    public Optional<ScreeningCase> lockCase(String tenantId, String caseId) {
        return jdbc.sql("SELECT *, list_versions::text AS lv FROM cus_screening_case WHERE tenant_id = ? AND case_id = ? FOR UPDATE")
                .params(tenantId, caseId).query(this::mapCase).optional();
    }

    @Override
    public Optional<ScreeningCase> readCase(String tenantId, String caseId) {
        return jdbc.sql("SELECT *, list_versions::text AS lv FROM cus_screening_case WHERE tenant_id = ? AND case_id = ?")
                .params(tenantId, caseId).query(this::mapCase).optional();
    }

    @Override
    public List<ScreeningCase> casesByStatus(String tenantId, String status) {
        return jdbc.sql("SELECT *, list_versions::text AS lv FROM cus_screening_case WHERE tenant_id = ? AND status = ? ORDER BY opened_at, case_id")
                .params(tenantId, status).query(this::mapCase).list();
    }

    @Override
    public void insertCase(ScreeningCase c) {
        jdbc.sql("INSERT INTO cus_screening_case (tenant_id, case_id, party_id, list_id, entry_id, entry_version, status, score, hit_class, "
                        + "run_id, list_versions, last_seen_run_id, version, opened_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?)")
                .params(c.tenantId(), c.caseId(), c.partyId(), c.listId(), c.entryId(), c.entryVersion(), c.status().name(), c.score(),
                        c.hitClass().name(), c.runId(), json.writeValueAsString(c.listVersions()), c.lastSeenRunId(), c.version(),
                        ts(c.openedAt()), ts(c.updatedAt()))
                .update();
    }

    @Override
    public void updateCase(ScreeningCase c) {
        int n = jdbc.sql("UPDATE cus_screening_case SET entry_version = ?, status = ?, score = ?, hit_class = ?, run_id = ?, "
                        + "list_versions = ?::jsonb, last_seen_run_id = ?, version = ?, updated_at = ? "
                        + "WHERE tenant_id = ? AND case_id = ? AND version = ?")
                .params(c.entryVersion(), c.status().name(), c.score(), c.hitClass().name(), c.runId(),
                        json.writeValueAsString(c.listVersions()), c.lastSeenRunId(), c.version(), ts(c.updatedAt()),
                        c.tenantId(), c.caseId(), c.version() - 1)
                .update();
        if (n != 1) {
            throw new IllegalStateException("case " + c.caseId() + " was not at version " + (c.version() - 1));
        }
    }

    @Override
    public List<Hold> activeHolds(String tenantId, String partyId) {
        return jdbc.sql("SELECT hold_id, party_id, kind, source_type, source_id FROM cus_party_hold "
                        + "WHERE tenant_id = ? AND party_id = ? AND status = 'ACTIVE' ORDER BY hold_id")
                .params(tenantId, partyId)
                .query((rs, n) -> new Hold(rs.getString(1), rs.getString(2), HoldKind.valueOf(rs.getString(3)), rs.getString(4), rs.getString(5)))
                .list();
    }

    @Override
    public void insertHold(String tenantId, Hold h, String actorType, String placedBy, Instant at) {
        jdbc.sql("INSERT INTO cus_party_hold (tenant_id, hold_id, party_id, kind, source_type, source_id, status, actor_type, placed_by, placed_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, 'ACTIVE', ?, ?, ?)")
                .params(tenantId, h.holdId(), h.partyId(), h.kind().name(), h.sourceType(), h.sourceId(), actorType, placedBy, ts(at))
                .update();
    }

    @Override
    public void releaseHold(String tenantId, String holdId, String releasedBy, Instant at) {
        jdbc.sql("UPDATE cus_party_hold SET status = 'RELEASED', released_by = ?, released_at = ? "
                        + "WHERE tenant_id = ? AND hold_id = ? AND status = 'ACTIVE'")
                .params(releasedBy, ts(at), tenantId, holdId).update();
    }

    @Override
    public void writeProjection(String tenantId, String partyId, Projection p) {
        int n = jdbc.sql("UPDATE cus_party SET restricted = ?, status = ? WHERE tenant_id = ? AND party_id = ?")
                .params(p.restricted(), p.status(), tenantId, partyId).update();
        if (n != 1) {
            throw new IllegalStateException("party " + partyId + " was not updated");
        }
    }

    @Override
    public void insertChange(ControlChange c) {
        jdbc.sql("INSERT INTO cus_control_change (tenant_id, change_id, case_id, case_version, party_id, action, reason, content_hash, status, "
                        + "maker_id, proposed_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(c.tenantId(), c.changeId(), c.caseId(), c.caseVersion(), c.partyId(), c.action().name(), c.reason(), c.contentHash(),
                        c.status().name(), c.makerId(), ts(c.proposedAt()))
                .update();
    }

    @Override
    public Optional<ControlChange> lockChange(String tenantId, String changeId) {
        return jdbc.sql("SELECT * FROM cus_control_change WHERE tenant_id = ? AND change_id = ? FOR UPDATE")
                .params(tenantId, changeId).query(JdbcScreeningStore::mapChange).optional();
    }

    @Override
    public Optional<ControlChange> readChange(String tenantId, String changeId) {
        return jdbc.sql("SELECT * FROM cus_control_change WHERE tenant_id = ? AND change_id = ?")
                .params(tenantId, changeId).query(JdbcScreeningStore::mapChange).optional();
    }

    @Override
    public boolean hasPendingChange(String tenantId, String caseId) {
        return jdbc.sql("SELECT count(*) FROM cus_control_change WHERE tenant_id = ? AND case_id = ? AND status = 'PENDING'")
                .params(tenantId, caseId).query(Long.class).single() > 0;
    }

    @Override
    public void updateChange(ControlChange c) {
        jdbc.sql("UPDATE cus_control_change SET status = ?, checker_id = ?, decision_reason = ?, decided_at = ? WHERE tenant_id = ? AND change_id = ?")
                .params(c.status().name(), c.checkerId(), c.decisionReason(), ts(c.decidedAt()), c.tenantId(), c.changeId()).update();
    }

    @Override
    public void appendAudit(AuditEntry e) {
        Detail d = e.detail() == null ? Detail.NONE : e.detail();
        jdbc.sql("INSERT INTO customer_audit.cus_control_audit (tenant_id, audit_id, actor, actor_type, event, subject_type, subject_id, run_id, "
                        + "list_versions, reason_code, at, before_state, after_state, party_id, case_id, content_hash, reason, decision_reason, "
                        + "correlation_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, ?, ?, ?)")
                .params(e.tenantId(), e.auditId(), e.actor(), e.actorType(), e.event(), e.subjectType(), e.subjectId(), e.runId(),
                        e.listVersions() == null ? null : json.writeValueAsString(e.listVersions()), e.reasonCode(), ts(e.at()),
                        e.before() == null ? null : json.writeValueAsString(e.before()),
                        e.after() == null ? null : json.writeValueAsString(e.after()),
                        d.partyId(), d.caseId(), d.contentHash(), d.reason(), d.decisionReason(), d.correlationId())
                .update();
    }

    private ScreeningCase mapCase(ResultSet rs, int n) throws SQLException {
        return new ScreeningCase(rs.getString("tenant_id"), rs.getString("case_id"), rs.getString("party_id"), rs.getString("list_id"),
                rs.getString("entry_id"), rs.getString("entry_version"), CaseStatus.valueOf(rs.getString("status")), rs.getInt("score"),
                HitClass.valueOf(rs.getString("hit_class")), rs.getString("run_id"), json.readValue(rs.getString("lv"), VERSIONS),
                rs.getString("last_seen_run_id"), rs.getLong("version"), rs.getTimestamp("opened_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }

    private static ControlChange mapChange(ResultSet rs, int n) throws SQLException {
        var decided = rs.getTimestamp("decided_at");
        return new ControlChange(rs.getString("tenant_id"), rs.getString("change_id"), rs.getString("case_id"), rs.getLong("case_version"),
                rs.getString("party_id"), Action.valueOf(rs.getString("action")), rs.getString("reason"), rs.getString("content_hash"),
                ControlChange.Status.valueOf(rs.getString("status")), rs.getString("maker_id"), rs.getString("checker_id"),
                rs.getString("decision_reason"), rs.getTimestamp("proposed_at").toInstant(), decided == null ? null : decided.toInstant());
    }

    private static java.sql.Timestamp ts(Instant i) {
        return i == null ? null : java.sql.Timestamp.from(i);
    }
}
