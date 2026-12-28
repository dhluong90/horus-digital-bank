package com.horus.bap.payments.adapter.out.persistence;

import com.horus.bap.payments.application.port.out.ControlStore;
import com.horus.bap.payments.domain.model.BlockNames;
import com.horus.bap.payments.domain.model.BlockStatus;
import com.horus.bap.payments.domain.model.ControlAuditEntry;
import com.horus.bap.payments.domain.model.ControlKind;
import com.horus.bap.payments.domain.model.PaymentBlock;
import com.horus.bap.payments.domain.model.PaymentControl;
import com.horus.bap.payments.domain.model.TypeKillSwitch;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

public class JdbcControlStore implements ControlStore {

    private static final TypeReference<List<TypeKillSwitch>> SWITCHES = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public JdbcControlStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Optional<PaymentControl> findControl(String tenantId, String partyId) {
        return jdbc.sql("SELECT * FROM pay_payment_control WHERE tenant_id = ? AND party_id = ?")
            .params(tenantId, partyId)
            .query(JdbcControlStore::mapControl)
            .optional();
    }

    @Override
    public Optional<PaymentControl> findControlForUpdate(String tenantId, String partyId) {
        return jdbc.sql("SELECT * FROM pay_payment_control WHERE tenant_id = ? AND party_id = ? FOR UPDATE")
            .params(tenantId, partyId)
            .query(JdbcControlStore::mapControl)
            .optional();
    }

    @Override
    public boolean upsertControl(PaymentControl c, long expectedVersion) {
        if (expectedVersion == 0L) {
            int inserted = jdbc.sql("""
                INSERT INTO pay_payment_control (
                    tenant_id, party_id, kill_switch, kill_switch_reason, kill_switch_at, version, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (tenant_id, party_id) DO NOTHING
                """)
                .params(
                    c.tenantId(),
                    c.partyId(),
                    c.killSwitch(),
                    c.killSwitchReason(),
                    ts(c.killSwitchActivatedAt()),
                    c.version(),
                    ts(c.updatedAt())
                )
                .update();
            return inserted == 1;
        }
        int updated = jdbc.sql("""
            UPDATE pay_payment_control
               SET kill_switch = ?, kill_switch_reason = ?, kill_switch_at = ?, version = ?, updated_at = ?
             WHERE tenant_id = ? AND party_id = ? AND version = ?
            """)
            .params(
                c.killSwitch(),
                c.killSwitchReason(),
                ts(c.killSwitchActivatedAt()),
                c.version(),
                ts(c.updatedAt()),
                c.tenantId(),
                c.partyId(),
                expectedVersion
            )
            .update();
        return updated == 1;
    }

    @Override
    public Instant now() {
        return jdbc.sql("SELECT clock_timestamp()").query((rs, n) -> rs.getTimestamp(1).toInstant()).single();
    }

    @Override
    public void lockBlocksOf(String tenantId, String partyId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))").param("customer-block|" + tenantId + "|" + partyId)
            .query().singleRow();
    }

    @Override
    public void insertBlock(PaymentBlock b) {
        jdbc.sql("""
            INSERT INTO pay_payment_block (
                tenant_id, block_id, party_id, payment_type, status, reason,
                created_by, created_at, expires_at, version, party_name_masked, created_by_name
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """)
            .params(
                b.tenantId(),
                b.blockId(),
                b.partyId(),
                b.paymentType(),
                b.status().name(),
                b.reason(),
                b.createdBy(),
                ts(b.createdAt()),
                ts(b.expiresAt()),
                b.version(),
                b.names().partyMasked(),
                b.names().createdBy()
            )
            .update();
    }

    @Override
    public Optional<PaymentBlock> findBlock(String tenantId, String blockId) {
        return jdbc.sql("SELECT * FROM pay_payment_block WHERE tenant_id = ? AND block_id = ?")
            .params(tenantId, blockId)
            .query(JdbcControlStore::mapBlock)
            .optional();
    }

    @Override
    public Optional<PaymentBlock> findBlockForUpdate(String tenantId, String blockId) {
        return jdbc.sql("SELECT * FROM pay_payment_block WHERE tenant_id = ? AND block_id = ? FOR UPDATE")
            .params(tenantId, blockId)
            .query(JdbcControlStore::mapBlock)
            .optional();
    }

    @Override
    public boolean updateBlock(PaymentBlock b, long expectedVersion) {
        int rows = jdbc.sql("""
            UPDATE pay_payment_block
               SET status = ?, approved_by = ?, approved_at = ?, lifted_by = ?, lifted_at = ?,
                   lifted_reason = ?, version = ?, approved_by_name = ?, lifted_by_name = ?
             WHERE tenant_id = ? AND block_id = ? AND version = ?
            """)
            .params(
                b.status().name(),
                b.approvedBy(),
                ts(b.approvedAt()),
                b.liftedBy(),
                ts(b.liftedAt()),
                b.liftedReason(),
                b.version(),
                b.names().approvedBy(),
                b.names().liftedBy(),
                b.tenantId(),
                b.blockId(),
                expectedVersion
            )
            .update();
        return rows == 1;
    }

    @Override
    public List<PaymentBlock> findEffectiveCandidateBlocks(String tenantId, String partyId) {
        return jdbc.sql("""
            SELECT * FROM pay_payment_block
             WHERE tenant_id = ?
               AND (party_id IS NULL OR party_id = ?)
               AND status IN ('PENDING_APPROVAL', 'APPROVED')
             ORDER BY created_at DESC, block_id DESC
            """)
            .params(tenantId, partyId)
            .query(JdbcControlStore::mapBlock)
            .list();
    }

    @Override
    public List<PaymentBlock> findLapsingBlocksForUpdate(String tenantId, Instant now) {
        return jdbc.sql("""
            SELECT * FROM pay_payment_block
             WHERE tenant_id = ?
               AND status = 'PENDING_APPROVAL'
               AND expires_at <= ?
             FOR UPDATE
            """)
            .params(tenantId, ts(now))
            .query(JdbcControlStore::mapBlock)
            .list();
    }

    @Override
    public List<PaymentBlock> listBlocks(String tenantId, String partyId) {
        if (partyId == null || partyId.isBlank()) {
            return jdbc.sql("""
                SELECT * FROM pay_payment_block
                 WHERE tenant_id = ?
                 ORDER BY created_at DESC, block_id DESC
                """)
                .params(tenantId)
                .query(JdbcControlStore::mapBlock)
                .list();
        }
        return jdbc.sql("""
            SELECT * FROM pay_payment_block
             WHERE tenant_id = ? AND (party_id IS NULL OR party_id = ?)
             ORDER BY created_at DESC, block_id DESC
            """)
            .params(tenantId, partyId)
            .query(JdbcControlStore::mapBlock)
            .list();
    }

    @Override
    public void insertAudit(ControlAuditEntry e) {
        jdbc.sql("""
            INSERT INTO pay_control_audit (
                tenant_id, audit_id, control_kind, subject_id, party_id, action, actor, reason, occurred_at,
                replaced_switches
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)
            """)
            .params(
                e.tenantId(),
                e.auditId(),
                e.controlKind().name(),
                e.subjectId(),
                e.partyId(),
                e.action(),
                e.actor(),
                e.reason(),
                ts(e.occurredAt()),
                e.replacedSwitches().isEmpty() ? null : json.writeValueAsString(e.replacedSwitches())
            )
            .update();
    }

    @Override
    public List<ControlAuditEntry> listAudit(String tenantId, String partyId, int limit) {
        if (partyId == null || partyId.isBlank()) {
            return jdbc.sql("""
                SELECT * FROM pay_control_audit
                 WHERE tenant_id = ?
                 ORDER BY occurred_at DESC, audit_id DESC
                 LIMIT ?
                """)
                .params(tenantId, limit)
                .query(this::mapAudit)
                .list();
        }
        return jdbc.sql("""
            SELECT * FROM pay_control_audit
             WHERE tenant_id = ? AND (party_id = ? OR party_id IS NULL)
             ORDER BY occurred_at DESC, audit_id DESC
             LIMIT ?
            """)
            .params(tenantId, partyId, limit)
            .query(this::mapAudit)
            .list();
    }

    private static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private static PaymentControl mapControl(ResultSet rs, int n) throws SQLException {
        return new PaymentControl(
            rs.getString("tenant_id"),
            rs.getString("party_id"),
            rs.getBoolean("kill_switch"),
            rs.getString("kill_switch_reason"),
            instant(rs.getTimestamp("kill_switch_at")),
            rs.getLong("version"),
            instant(rs.getTimestamp("updated_at"))
        );
    }

    private static PaymentBlock mapBlock(ResultSet rs, int n) throws SQLException {
        return new PaymentBlock(
            rs.getString("tenant_id"),
            rs.getString("block_id"),
            rs.getString("party_id"),
            rs.getString("payment_type"),
            BlockStatus.valueOf(rs.getString("status")),
            rs.getString("reason"),
            rs.getString("created_by"),
            instant(rs.getTimestamp("created_at")),
            instant(rs.getTimestamp("expires_at")),
            rs.getString("approved_by"),
            instant(rs.getTimestamp("approved_at")),
            rs.getString("lifted_by"),
            instant(rs.getTimestamp("lifted_at")),
            rs.getString("lifted_reason"),
            rs.getLong("version"),
            new BlockNames(rs.getString("party_name_masked"), rs.getString("created_by_name"), rs.getString("approved_by_name"),
                rs.getString("lifted_by_name"))
        );
    }

    private ControlAuditEntry mapAudit(ResultSet rs, int n) throws SQLException {
        String replaced = rs.getString("replaced_switches");
        return new ControlAuditEntry(
            rs.getString("tenant_id"),
            rs.getString("audit_id"),
            ControlKind.valueOf(rs.getString("control_kind")),
            rs.getString("subject_id"),
            rs.getString("party_id"),
            rs.getString("action"),
            rs.getString("actor"),
            rs.getString("reason"),
            instant(rs.getTimestamp("occurred_at")),
            replaced == null ? List.of() : json.readValue(replaced, SWITCHES)
        );
    }
}
