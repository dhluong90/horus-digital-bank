package com.horus.bap.payments.adapter.out.persistence;

import com.horus.bap.payments.application.port.out.MatchScheduleStore;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The tenants the daily match runs for: those that have orders, the stored rows the other background jobs read their tenant from. */
public class JdbcMatchTenants implements MatchScheduleStore.Tenants {

    private final JdbcClient jdbc;

    public JdbcMatchTenants(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<String> tenants() {
        return jdbc.sql("SELECT DISTINCT tenant_id FROM pay_order ORDER BY tenant_id").query(String.class).list();
    }
}
