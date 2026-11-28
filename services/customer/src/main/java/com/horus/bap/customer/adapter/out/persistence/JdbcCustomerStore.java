package com.horus.bap.customer.adapter.out.persistence;

import com.horus.bap.customer.application.port.out.CustomerStore;
import com.horus.bap.customer.domain.model.Party;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcCustomerStore implements CustomerStore {

    private final JdbcClient jdbc;

    public JdbcCustomerStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Party> party(String tenantId, String partyId) {
        return jdbc.sql("SELECT * FROM cus_party WHERE tenant_id = ? AND party_id = ?")
                .params(tenantId, partyId)
                .query(JdbcCustomerStore::mapParty)
                .optional();
    }

    private static Party mapParty(ResultSet rs, int n) throws SQLException {
        return new Party(rs.getString("tenant_id"), rs.getString("party_id"), rs.getString("full_name"),
                rs.getString("status"), rs.getString("kyc_state"), rs.getString("segment"),
                rs.getBoolean("restricted"), rs.getString("channel"), rs.getString("mobile"), rs.getString("email"));
    }
}
