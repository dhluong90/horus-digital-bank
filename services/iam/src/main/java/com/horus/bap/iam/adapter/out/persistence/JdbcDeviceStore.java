package com.horus.bap.iam.adapter.out.persistence;

import com.horus.bap.iam.application.port.out.DeviceStore;
import com.horus.bap.iam.domain.model.DeviceBinding;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcDeviceStore implements DeviceStore {

    private final JdbcClient jdbc;

    public JdbcDeviceStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<DeviceBinding> findDevice(String tenantId, String partyId, String deviceId) {
        return jdbc.sql("""
                        SELECT tenant_id, party_id, device_id, device_label, status, activated_at
                        FROM iam_device_binding
                        WHERE tenant_id = ? AND party_id = ? AND device_id = ?
                        """)
                .params(tenantId, partyId, deviceId)
                .query(JdbcDeviceStore::map)
                .optional();
    }

    private static DeviceBinding map(ResultSet rs, int row) throws SQLException {
        return new DeviceBinding(
                rs.getString("tenant_id"),
                rs.getString("party_id"),
                rs.getString("device_id"),
                rs.getString("device_label"),
                rs.getString("status"),
                rs.getTimestamp("activated_at").toInstant());
    }
}
