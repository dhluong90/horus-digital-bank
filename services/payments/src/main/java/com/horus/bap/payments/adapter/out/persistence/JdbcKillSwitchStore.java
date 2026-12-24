package com.horus.bap.payments.adapter.out.persistence;

import com.horus.bap.payments.application.port.out.KillSwitchStore;
import com.horus.bap.payments.domain.model.KillSwitchChange;
import com.horus.bap.payments.domain.model.KillSwitchChangeStatus;
import com.horus.bap.payments.domain.model.TypeKillSwitch;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcKillSwitchStore implements KillSwitchStore {

    private final JdbcClient jdbc;

    public JdbcKillSwitchStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insertChange(KillSwitchChange c) {
        jdbc.sql("""
            INSERT INTO pay_kill_switch_change (tenant_id, change_id, payment_type, switch_off, status, reason, proposed_by,
                                                proposed_at, version, lifts)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """)
            .params(c.tenantId(), c.changeId(), c.paymentType(), c.switchOff(), c.status().name(), c.reason(), c.proposedBy(),
                Timestamp.from(c.proposedAt()), c.version(), c.lifts().toArray(String[]::new))
            .update();
    }

    @Override
    public Optional<KillSwitchChange> findChange(String tenantId, String changeId) {
        return jdbc.sql("SELECT * FROM pay_kill_switch_change WHERE tenant_id = ? AND change_id = ?")
            .params(tenantId, changeId).query(JdbcKillSwitchStore::mapChange).optional();
    }

    @Override
    public Optional<KillSwitchChange> findChangeForUpdate(String tenantId, String changeId) {
        return jdbc.sql("SELECT * FROM pay_kill_switch_change WHERE tenant_id = ? AND change_id = ? FOR UPDATE")
            .params(tenantId, changeId).query(JdbcKillSwitchStore::mapChange).optional();
    }

    @Override
    public boolean updateChange(KillSwitchChange c, long expectedVersion) {
        return jdbc.sql("""
            UPDATE pay_kill_switch_change
               SET status = ?, decided_by = ?, decided_at = ?, decision_reason = ?, version = ?
             WHERE tenant_id = ? AND change_id = ? AND version = ?
            """)
            .params(c.status().name(), c.decidedBy(), c.decidedAt() == null ? null : Timestamp.from(c.decidedAt()),
                c.decisionReason(), c.version(), c.tenantId(), c.changeId(), expectedVersion)
            .update() == 1;
    }

    @Override
    public List<KillSwitchChange> listChanges(String tenantId, KillSwitchChangeStatus status) {
        if (status == null) {
            return jdbc.sql("SELECT * FROM pay_kill_switch_change WHERE tenant_id = ? ORDER BY proposed_at DESC, change_id DESC")
                .params(tenantId).query(JdbcKillSwitchStore::mapChange).list();
        }
        return jdbc.sql("""
            SELECT * FROM pay_kill_switch_change WHERE tenant_id = ? AND status = ? ORDER BY proposed_at DESC, change_id DESC
            """)
            .params(tenantId, status.name()).query(JdbcKillSwitchStore::mapChange).list();
    }

    @Override
    public void upsertSwitch(TypeKillSwitch k) {
        jdbc.sql("""
            INSERT INTO pay_kill_switch (tenant_id, payment_type, switch_off, reason, change_id, proposed_by, approved_by, approved_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (tenant_id, payment_type) DO UPDATE
               SET switch_off = EXCLUDED.switch_off, reason = EXCLUDED.reason, change_id = EXCLUDED.change_id,
                   proposed_by = EXCLUDED.proposed_by, approved_by = EXCLUDED.approved_by, approved_at = EXCLUDED.approved_at
            """)
            .params(k.tenantId(), k.paymentType(), k.switchOff(), k.reason(), k.changeId(), k.proposedBy(), k.approvedBy(),
                Timestamp.from(k.approvedAt()))
            .update();
    }

    @Override
    public List<TypeKillSwitch> listSwitches(String tenantId) {
        return jdbc.sql("SELECT * FROM pay_kill_switch WHERE tenant_id = ? ORDER BY payment_type")
            .params(tenantId).query(JdbcKillSwitchStore::mapSwitch).list();
    }

    @Override
    public void deleteSwitches(String tenantId, Collection<String> paymentTypes) {
        jdbc.sql("DELETE FROM pay_kill_switch WHERE tenant_id = ? AND payment_type = ANY (?)")
            .params(tenantId, paymentTypes.toArray(String[]::new)).update();
    }

    @Override
    public void lockType(String tenantId, String paymentType) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))").param("pay_kill_switch|" + tenantId + "|" + paymentType)
            .query((rs, n) -> true).single();
    }

    @Override
    public List<TypeKillSwitch> listEarlierStops(String tenantId) {
        return jdbc.sql("SELECT * FROM pay_kill_switch_earlier_stop WHERE tenant_id = ?")
            .params(tenantId).query(JdbcKillSwitchStore::mapSwitch).list();
    }

    @Override
    public void insertEarlierStop(TypeKillSwitch k) {
        jdbc.sql("""
            INSERT INTO pay_kill_switch_earlier_stop (tenant_id, change_id, payment_type, reason, proposed_by, approved_by, approved_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            """)
            .params(k.tenantId(), k.changeId(), k.paymentType(), k.reason(), k.proposedBy(), k.approvedBy(), Timestamp.from(k.approvedAt()))
            .update();
    }

    @Override
    public void deleteEarlierStops(String tenantId, Collection<String> paymentTypes) {
        jdbc.sql("DELETE FROM pay_kill_switch_earlier_stop WHERE tenant_id = ? AND payment_type = ANY (?)")
            .params(tenantId, paymentTypes.toArray(String[]::new)).update();
    }

    private static KillSwitchChange mapChange(ResultSet rs, int row) throws SQLException {
        return new KillSwitchChange(rs.getString("tenant_id"), rs.getString("change_id"), rs.getString("payment_type"),
            rs.getBoolean("switch_off"), KillSwitchChangeStatus.valueOf(rs.getString("status")), rs.getString("reason"),
            rs.getString("proposed_by"), rs.getTimestamp("proposed_at").toInstant(), rs.getString("decided_by"),
            instant(rs, "decided_at"), rs.getString("decision_reason"), rs.getLong("version"),
            List.of((String[]) rs.getArray("lifts").getArray()));
    }

    private static TypeKillSwitch mapSwitch(ResultSet rs, int row) throws SQLException {
        return new TypeKillSwitch(rs.getString("tenant_id"), rs.getString("payment_type"), rs.getBoolean("switch_off"),
            rs.getString("reason"), rs.getString("change_id"), rs.getString("proposed_by"), rs.getString("approved_by"),
            rs.getTimestamp("approved_at").toInstant());
    }

    private static Instant instant(ResultSet rs, String col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toInstant();
    }
}
