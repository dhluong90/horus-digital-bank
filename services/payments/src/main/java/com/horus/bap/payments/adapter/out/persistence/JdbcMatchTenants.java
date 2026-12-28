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
        // One probe of the tenant-first index per bank, not a read of every order.
        return jdbc.sql("""
                WITH RECURSIVE banks(tenant_id) AS (
                    (SELECT tenant_id FROM pay_order ORDER BY tenant_id LIMIT 1)
                    UNION ALL
                    SELECT (SELECT o.tenant_id FROM pay_order o WHERE o.tenant_id > banks.tenant_id ORDER BY o.tenant_id LIMIT 1)
                    FROM banks WHERE banks.tenant_id IS NOT NULL)
                SELECT tenant_id FROM banks WHERE tenant_id IS NOT NULL ORDER BY tenant_id""").query(String.class).list();
    }
}
