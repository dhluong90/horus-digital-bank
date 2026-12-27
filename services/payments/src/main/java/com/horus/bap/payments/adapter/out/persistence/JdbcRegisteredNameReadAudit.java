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
        insert(tenantId, lookupId, caller, null, null, found, at, kind);
    }

    @Override
    public void recordOwnBank(String tenantId, String accountId, String caller, String partyId, boolean knownPayee, boolean found, Instant at) {
        insert(tenantId, accountId, caller, partyId, knownPayee, found, at, OWN_BANK_NAME);
    }

    private void insert(String tenantId, String lookupId, String caller, String partyId, Boolean knownPayee, boolean found, Instant at, String kind) {
        jdbc.sql("""
                INSERT INTO pay_registered_name_read_audit (tenant_id, audit_id, lookup_id, caller, found, at, kind, party_id, known_payee)
                VALUES (:t, :id, :l, :c, :f, :at, :k, :p, :kp)""")
            .param("t", tenantId).param("id", Ulid.prefixed("rna")).param("l", lookupId).param("c", caller == null ? "unknown" : caller)
            .param("k", kind).param("p", partyId, java.sql.Types.VARCHAR).param("kp", knownPayee, java.sql.Types.BOOLEAN).param("f", found).param("at", Timestamp.from(at)).update();
    }
}
