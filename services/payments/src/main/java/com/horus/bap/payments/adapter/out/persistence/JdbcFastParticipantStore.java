package com.horus.bap.payments.adapter.out.persistence;

import com.horus.bap.payments.application.port.out.FastParticipantStore;
import com.horus.bap.payments.domain.model.FastParticipant;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcFastParticipantStore implements FastParticipantStore {

    private final JdbcClient jdbc;

    public JdbcFastParticipantStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<FastParticipant> list(Boolean active) {
        if (active == null) {
            return jdbc.sql("SELECT * FROM pay_fast_participant ORDER BY bank_code")
                .query(JdbcFastParticipantStore::map)
                .list();
        }
        return jdbc.sql("SELECT * FROM pay_fast_participant WHERE active = ? ORDER BY bank_code")
            .params(active)
            .query(JdbcFastParticipantStore::map)
            .list();
    }

    @Override
    public Optional<FastParticipant> findByBankCode(String bankCode) {
        return jdbc.sql("SELECT * FROM pay_fast_participant WHERE bank_code = ?")
            .params(bankCode)
            .query(JdbcFastParticipantStore::map)
            .optional();
    }

    private static FastParticipant map(ResultSet rs, int n) throws SQLException {
        return new FastParticipant(
            rs.getString("bank_code"),
            rs.getString("bank_name"),
            rs.getString("bic"),
            rs.getString("account_format_regex"),
            rs.getInt("min_length"),
            rs.getInt("max_length"),
            rs.getBoolean("active")
        );
    }
}
