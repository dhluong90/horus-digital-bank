package com.horus.bap.payments.adapter.out.persistence;

import com.horus.bap.payments.application.port.out.ProxyRegistrationStore;
import com.horus.bap.payments.domain.model.ProxyRegistration;
import com.horus.bap.payments.domain.model.ProxyRegistration.Status;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcProxyRegistrationStore implements ProxyRegistrationStore {

    private final JdbcClient jdbc;

    public JdbcProxyRegistrationStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insert(ProxyRegistration r, Instant usedAt) {
        // The step-up reference is spent first: a second use of it, for any registration or order, inserts nothing.
        int used = jdbc.sql("""
                INSERT INTO pay_step_up_use (tenant_id, authorisation_ref, payment_id, used_at)
                VALUES (:t, :ref, :id, :at) ON CONFLICT DO NOTHING""")
                .param("t", r.tenantId()).param("ref", r.authorisationRef()).param("id", r.registrationId())
                .param("at", Timestamp.from(usedAt)).update();
        if (used == 0) {
            return false;
        }
        jdbc.sql("""
                INSERT INTO pay_proxy_registration (tenant_id, registration_id, party_id, proxy_type, masked_proxy, account_id,
                    masked_name, hub_registration_id, authorisation_ref, status, registered_at)
                VALUES (:t, :id, :p, :type, :mp, :acc, :mn, :hub, :ref, 'ACTIVE', :at)""")
                .param("t", r.tenantId()).param("id", r.registrationId()).param("p", r.partyId()).param("type", r.proxyType())
                .param("mp", r.maskedProxy()).param("acc", r.accountId()).param("mn", r.maskedName())
                .param("hub", r.hubRegistrationId()).param("ref", r.authorisationRef()).param("at", Timestamp.from(r.registeredAt()))
                .update();
        return true;
    }

    @Override
    public Optional<ProxyRegistration> find(String tenantId, String partyId, String registrationId) {
        return jdbc.sql("SELECT * FROM pay_proxy_registration WHERE tenant_id = :t AND party_id = :p AND registration_id = :id")
                .param("t", tenantId).param("p", partyId).param("id", registrationId).query(JdbcProxyRegistrationStore::map).optional();
    }

    @Override
    public List<ProxyRegistration> active(String tenantId, String partyId) {
        return jdbc.sql("""
                SELECT * FROM pay_proxy_registration WHERE tenant_id = :t AND party_id = :p AND status = 'ACTIVE'
                ORDER BY registered_at, registration_id""")
                .param("t", tenantId).param("p", partyId).query(JdbcProxyRegistrationStore::map).list();
    }

    @Override
    public boolean markRemoved(String tenantId, String partyId, String registrationId, Instant at) {
        return jdbc.sql("""
                UPDATE pay_proxy_registration SET status = 'REMOVED', removed_at = :at
                WHERE tenant_id = :t AND party_id = :p AND registration_id = :id AND status = 'ACTIVE'""")
                .param("t", tenantId).param("p", partyId).param("id", registrationId).param("at", Timestamp.from(at)).update() == 1;
    }

    private static ProxyRegistration map(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        Timestamp removed = rs.getTimestamp("removed_at");
        return new ProxyRegistration(rs.getString("tenant_id"), rs.getString("registration_id"), rs.getString("party_id"),
                rs.getString("proxy_type"), rs.getString("masked_proxy"), rs.getString("account_id"), rs.getString("masked_name"),
                rs.getString("hub_registration_id"), rs.getString("authorisation_ref"), Status.valueOf(rs.getString("status")),
                rs.getTimestamp("registered_at").toInstant(), removed == null ? null : removed.toInstant());
    }
}
