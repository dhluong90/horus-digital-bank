package com.horus.bap.payments.adapter.out.persistence;

import com.horus.bap.commons.web.Ulid;
import com.horus.bap.payments.application.port.out.RegisteredNameReadAudit;
import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Appends to {@code pay_registered_name_read_audit} (V51). */
public class JdbcRegisteredNameReadAudit implements RegisteredNameReadAudit {

    private final JdbcClient jdbc;

    public JdbcRegisteredNameReadAudit(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void record(String tenantId, String lookupId, String caller, boolean found, Instant at, String kind) {
        jdbc.sql("""
                INSERT INTO pay_registered_name_read_audit (tenant_id, audit_id, lookup_id, caller, found, at, kind)
                VALUES (:t, :id, :l, :c, :f, :at, :k)""")
            .param("t", tenantId).param("id", Ulid.prefixed("rna")).param("l", lookupId).param("c", caller == null ? "unknown" : caller)
            .param("k", kind).param("f", found).param("at", Timestamp.from(at)).update();
    }
}
