package com.horus.bap.payments.adapter.out.persistence;

import com.horus.bap.payments.application.port.out.BillerStore;
import com.horus.bap.payments.domain.model.Biller;
import com.horus.bap.payments.domain.model.BillerStatus;
import com.horus.bap.payments.domain.model.SettlementMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcBillerStore implements BillerStore {

    private final JdbcClient jdbc;

    public JdbcBillerStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<Biller> list(String tenantId, BillerStatus status) {
        if (status == null) {
            return jdbc.sql("SELECT * FROM pay_biller WHERE tenant_id = ? ORDER BY biller_code")
                .params(tenantId)
                .query(JdbcBillerStore::map)
                .list();
        }
        return jdbc.sql("SELECT * FROM pay_biller WHERE tenant_id = ? AND status = ? ORDER BY biller_code")
            .params(tenantId, status.name())
            .query(JdbcBillerStore::map)
            .list();
    }

    @Override
    public Optional<Biller> findByCode(String tenantId, String billerCode) {
        return jdbc.sql("SELECT * FROM pay_biller WHERE tenant_id = ? AND biller_code = ?")
            .params(tenantId, billerCode)
            .query(JdbcBillerStore::map)
            .optional();
    }

    private static Biller map(ResultSet rs, int n) throws SQLException {
        return new Biller(
            rs.getString("tenant_id"),
            rs.getString("biller_code"),
            rs.getString("biller_name"),
            SettlementMode.valueOf(rs.getString("settlement_mode")),
            rs.getString("settlement_account_id"),
            rs.getString("settlement_bank_code"),
            rs.getString("reference_regex"),
            BillerStatus.valueOf(rs.getString("status")),
            rs.getString("kind"),
            rs.getString("reference_check")
        );
    }
}
