package com.horus.bap.payments.adapter.out.persistence;

import com.horus.bap.payments.application.port.out.CustomerLookupAudit;
import com.horus.bap.payments.domain.model.CustomerLookup;
import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcCustomerLookupAudit implements CustomerLookupAudit {

    private final JdbcClient jdbc;

    public JdbcCustomerLookupAudit(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void record(String tenantId, String auditId, String partyId, String actor, CustomerLookup.Outcome outcome, Instant at) {
        jdbc.sql("INSERT INTO pay_customer_lookup_audit (tenant_id, audit_id, party_id, actor, outcome, at) VALUES (?, ?, ?, ?, ?, ?)")
            .params(tenantId, auditId, partyId, actor, outcome.name(), Timestamp.from(at)).update();
    }
}
