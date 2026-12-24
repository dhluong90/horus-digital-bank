package com.horus.bap.payments.adapter.out.persistence;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.out.BankLimitStore;
import com.horus.bap.payments.domain.model.BankLimitCap;
import com.horus.bap.payments.domain.model.BankLimitChange;
import com.horus.bap.payments.domain.model.BankLimitChangeStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcBankLimitStore implements BankLimitStore {

    private final JdbcClient jdbc;

    public JdbcBankLimitStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insertChange(BankLimitChange c) {
        jdbc.sql("""
            INSERT INTO pay_bank_limit_change (
                tenant_id, change_id, limit_type, channel, currency, daily_minor, per_payment_minor,
                status, reason, proposed_by, proposed_at, version
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """)
            .params(c.tenantId(), c.changeId(), c.limitType(), c.channel(), c.dailyLimit().currency().getCurrencyCode(),
                c.dailyLimit().minorUnits(), c.perPaymentLimit().minorUnits(), c.status().name(), c.reason(),
                c.proposedBy(), Timestamp.from(c.proposedAt()), c.version())
            .update();
    }

    @Override
    public Optional<BankLimitChange> findChange(String tenantId, String changeId) {
        return jdbc.sql("SELECT * FROM pay_bank_limit_change WHERE tenant_id = ? AND change_id = ?")
            .params(tenantId, changeId).query(JdbcBankLimitStore::mapChange).optional();
    }

    @Override
    public Optional<BankLimitChange> findChangeForUpdate(String tenantId, String changeId) {
        return jdbc.sql("SELECT * FROM pay_bank_limit_change WHERE tenant_id = ? AND change_id = ? FOR UPDATE")
            .params(tenantId, changeId).query(JdbcBankLimitStore::mapChange).optional();
    }

    @Override
    public boolean updateChange(BankLimitChange c, long expectedVersion) {
        return jdbc.sql("""
            UPDATE pay_bank_limit_change
               SET status = ?, decided_by = ?, decided_at = ?, decision_reason = ?, version = ?
             WHERE tenant_id = ? AND change_id = ? AND version = ?
            """)
            .params(c.status().name(), c.decidedBy(), c.decidedAt() == null ? null : Timestamp.from(c.decidedAt()),
                c.decisionReason(), c.version(), c.tenantId(), c.changeId(), expectedVersion)
            .update() == 1;
    }

    @Override
    public List<BankLimitChange> listChanges(String tenantId, BankLimitChangeStatus status) {
        if (status == null) {
            return jdbc.sql("SELECT * FROM pay_bank_limit_change WHERE tenant_id = ? ORDER BY proposed_at DESC, change_id DESC")
                .params(tenantId).query(JdbcBankLimitStore::mapChange).list();
        }
        return jdbc.sql("""
            SELECT * FROM pay_bank_limit_change WHERE tenant_id = ? AND status = ?
             ORDER BY proposed_at DESC, change_id DESC
            """)
            .params(tenantId, status.name()).query(JdbcBankLimitStore::mapChange).list();
    }

    @Override
    public void upsertCap(BankLimitCap c) {
        jdbc.sql("""
            INSERT INTO pay_bank_limit_cap (
                tenant_id, limit_type, channel, currency, daily_minor, per_payment_minor, change_id, approved_by, approved_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (tenant_id, limit_type, channel) DO UPDATE
               SET currency = EXCLUDED.currency, daily_minor = EXCLUDED.daily_minor,
                   per_payment_minor = EXCLUDED.per_payment_minor, change_id = EXCLUDED.change_id,
                   approved_by = EXCLUDED.approved_by, approved_at = EXCLUDED.approved_at
            """)
            .params(c.tenantId(), c.limitType(), c.channel(), c.dailyLimit().currency().getCurrencyCode(),
                c.dailyLimit().minorUnits(), c.perPaymentLimit().minorUnits(), c.changeId(), c.approvedBy(),
                Timestamp.from(c.approvedAt()))
            .update();
    }

    @Override
    public List<BankLimitCap> listCaps(String tenantId) {
        return jdbc.sql("SELECT * FROM pay_bank_limit_cap WHERE tenant_id = ? ORDER BY limit_type, channel")
            .params(tenantId).query(JdbcBankLimitStore::mapCap).list();
    }

    @Override
    public List<BankLimitCap> removeCaps(String tenantId, Set<String> limitTypeNames, String channel) {
        return jdbc.sql("DELETE FROM pay_bank_limit_cap WHERE tenant_id = :tenant AND limit_type IN (:types) AND channel = :channel RETURNING *")
            .param("tenant", tenantId).param("types", limitTypeNames).param("channel", channel)
            .query(JdbcBankLimitStore::mapCap).list();
    }

    @Override
    public List<BankLimitCap> findApplicableCaps(String tenantId, Set<String> limitTypeNames, String channel) {
        if (channel == null || channel.isBlank()) {
            return jdbc.sql("SELECT * FROM pay_bank_limit_cap WHERE tenant_id = :tenant AND limit_type IN (:types)")
                .param("tenant", tenantId).param("types", limitTypeNames).query(JdbcBankLimitStore::mapCap).list();
        }
        return jdbc.sql("""
            SELECT * FROM pay_bank_limit_cap
             WHERE tenant_id = :tenant AND limit_type IN (:types) AND channel IN (:channel, 'ALL')
            """)
            .param("tenant", tenantId).param("types", limitTypeNames).param("channel", channel.trim().toUpperCase())
            .query(JdbcBankLimitStore::mapCap).list();
    }

    private static BankLimitChange mapChange(ResultSet rs, int row) throws SQLException {
        String currency = rs.getString("currency");
        return new BankLimitChange(rs.getString("tenant_id"), rs.getString("change_id"), rs.getString("limit_type"),
            rs.getString("channel"), Money.ofMinor(currency, rs.getLong("daily_minor")),
            Money.ofMinor(currency, rs.getLong("per_payment_minor")),
            BankLimitChangeStatus.valueOf(rs.getString("status")), rs.getString("reason"), rs.getString("proposed_by"),
            rs.getTimestamp("proposed_at").toInstant(), rs.getString("decided_by"), instant(rs, "decided_at"),
            rs.getString("decision_reason"), rs.getLong("version"));
    }

    private static BankLimitCap mapCap(ResultSet rs, int row) throws SQLException {
        String currency = rs.getString("currency");
        return new BankLimitCap(rs.getString("tenant_id"), rs.getString("limit_type"), rs.getString("channel"),
            Money.ofMinor(currency, rs.getLong("daily_minor")), Money.ofMinor(currency, rs.getLong("per_payment_minor")),
            rs.getString("change_id"), rs.getString("approved_by"), rs.getTimestamp("approved_at").toInstant());
    }

    private static Instant instant(ResultSet rs, String col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toInstant();
    }
}
