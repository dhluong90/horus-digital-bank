package com.horus.bap.payments.adapter.out.persistence;

import com.horus.bap.payments.application.port.out.OwnBankNameChecks;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/** {@code pay_own_bank_name_check} (V61). */
public class JdbcOwnBankNameChecks implements OwnBankNameChecks {

    private final JdbcClient jdbc;

    public JdbcOwnBankNameChecks(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void save(String tenantId, String partyId, String accountId, String registeredName, Instant checkedAt, Instant expiresAt) {
        jdbc.sql("""
                INSERT INTO pay_own_bank_name_check (tenant_id, party_id, account_id, name_registered, checked_at, expires_at)
                VALUES (:t, :p, :a, :n, :at, :until)
                ON CONFLICT (tenant_id, party_id, account_id) DO UPDATE
                    SET name_registered = excluded.name_registered, checked_at = excluded.checked_at, expires_at = excluded.expires_at""")
            .param("t", tenantId).param("p", partyId).param("a", accountId).param("n", registeredName)
            .param("at", Timestamp.from(checkedAt)).param("until", Timestamp.from(expiresAt)).update();
    }

    @Override
    public Optional<String> validName(String tenantId, String partyId, String accountId, Instant now) {
        return jdbc.sql("SELECT name_registered FROM pay_own_bank_name_check "
                + "WHERE tenant_id = :t AND party_id = :p AND account_id = :a AND expires_at > :now")
            .param("t", tenantId).param("p", partyId).param("a", accountId).param("now", Timestamp.from(now))
            .query(String.class).optional();
    }
}
