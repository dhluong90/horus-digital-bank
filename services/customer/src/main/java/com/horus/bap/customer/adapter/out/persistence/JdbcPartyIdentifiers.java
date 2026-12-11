package com.horus.bap.customer.adapter.out.persistence;

import com.horus.bap.customer.application.port.out.PartyIdentifiers;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcPartyIdentifiers implements PartyIdentifiers {

    private final JdbcClient jdbc;

    public JdbcPartyIdentifiers(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Held> of(String tenantId, String partyId) {
        return jdbc.sql("SELECT mobile, nric_hmac FROM cus_party WHERE tenant_id = :t AND party_id = :p")
                .param("t", tenantId).param("p", partyId)
                .query((rs, n) -> new Held(rs.getString("mobile"), rs.getString("nric_hmac"))).optional();
    }
}
