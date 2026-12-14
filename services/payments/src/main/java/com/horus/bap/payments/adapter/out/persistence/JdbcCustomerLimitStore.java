package com.horus.bap.payments.adapter.out.persistence;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.out.CustomerLimitStore;
import com.horus.bap.payments.domain.model.CustomerLimit;
import com.horus.bap.payments.domain.model.CustomerLimitAudit;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcCustomerLimitStore implements CustomerLimitStore {

    private static final String COLUMNS = """
            *, (pending_effective_at IS NOT NULL AND pending_effective_at <= now()) AS pending_due""";

    private final JdbcClient jdbc;

    public JdbcCustomerLimitStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<CustomerLimit> find(String tenantId, String partyId, String limitType) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM pay_customer_limit WHERE tenant_id = :t AND party_id = :p AND limit_type = :l")
                .param("t", tenantId).param("p", partyId).param("l", limitType).query(JdbcCustomerLimitStore::map).optional();
    }

    @Override
    public Optional<CustomerLimit> findForUpdate(String tenantId, String partyId, String limitType) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM pay_customer_limit WHERE tenant_id = :t AND party_id = :p AND limit_type = :l FOR UPDATE")
                .param("t", tenantId).param("p", partyId).param("l", limitType).query(JdbcCustomerLimitStore::map).optional();
    }

    @Override
    public List<CustomerLimit> list(String tenantId, String partyId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM pay_customer_limit WHERE tenant_id = :t AND party_id = :p ORDER BY limit_type")
                .param("t", tenantId).param("p", partyId).query(JdbcCustomerLimitStore::map).list();
    }

    @Override
    public boolean insert(CustomerLimit l, Instant now) {
        return jdbc.sql("""
                INSERT INTO pay_customer_limit (tenant_id, party_id, limit_type, currency, daily_minor, updated_at)
                VALUES (:t, :p, :l, :ccy, :d, :at) ON CONFLICT DO NOTHING""")
                .param("t", l.tenantId()).param("p", l.partyId()).param("l", l.limitType())
                .param("ccy", l.daily().currency().getCurrencyCode()).param("d", l.daily().minorUnits()).param("at", ts(now)).update() == 1;
    }

    @Override
    public boolean update(CustomerLimit n, Instant now) {
        return jdbc.sql("""
                UPDATE pay_customer_limit SET daily_minor = :d, pending_daily_minor = :pd, pending_requested_at = :pr,
                    pending_effective_at = :pe, pending_auth_ref = :ref, pending_auth_method = :method, version = version + 1,
                    updated_at = :at
                WHERE tenant_id = :t AND party_id = :p AND limit_type = :l AND version = :v""")
                .param("d", n.daily().minorUnits()).param("pd", n.pending() == null ? null : n.pending().minorUnits())
                .param("pr", ts(n.pendingRequestedAt())).param("pe", ts(n.pendingEffectiveAt())).param("ref", n.pendingAuthRef())
                .param("method", n.pendingAuthMethod()).param("at", ts(now)).param("t", n.tenantId()).param("p", n.partyId())
                .param("l", n.limitType()).param("v", n.version()).update() == 1;
    }

    @Override
    public boolean useStepUp(String tenantId, String authorisationRef, String changeKey, Instant at) {
        return jdbc.sql("""
                INSERT INTO pay_step_up_use (tenant_id, authorisation_ref, payment_id, used_at)
                VALUES (:t, :ref, :id, :at) ON CONFLICT DO NOTHING""")
                .param("t", tenantId).param("ref", authorisationRef).param("id", changeKey).param("at", ts(at)).update() == 1;
    }

    @Override
    public void audit(CustomerLimitAudit a) {
        jdbc.sql("""
                INSERT INTO pay_customer_limit_audit (tenant_id, party_id, limit_type, action, actor, currency, previous_minor, new_minor,
                    effective_at, authorisation_ref, auth_method, at)
                VALUES (:t, :p, :l, :action, :actor, :ccy, :prev, :next, :eff, :ref, :method, :at)""")
                .param("t", a.tenantId()).param("p", a.partyId()).param("l", a.limitType()).param("action", a.action().name())
                .param("actor", a.actor()).param("ccy", a.next().currency().getCurrencyCode())
                .param("prev", a.previous() == null ? null : a.previous().minorUnits()).param("next", a.next().minorUnits())
                .param("eff", ts(a.effectiveAt())).param("ref", a.authorisationRef()).param("method", a.authMethod()).param("at", ts(a.at()))
                .update();
    }

    @Override
    public List<CustomerLimit> claimDueForUpdate(int limit) {
        return jdbc.sql("SELECT " + COLUMNS + """
                 FROM pay_customer_limit
                WHERE pending_daily_minor IS NOT NULL AND pending_effective_at <= now()
                ORDER BY pending_effective_at LIMIT :limit FOR UPDATE SKIP LOCKED""")
                .param("limit", limit).query(JdbcCustomerLimitStore::map).list();
    }

    private static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    private static CustomerLimit map(ResultSet rs, int n) throws SQLException {
        String ccy = rs.getString("currency").trim();
        long pending = rs.getLong("pending_daily_minor");
        boolean hasPending = !rs.wasNull();
        return new CustomerLimit(rs.getString("tenant_id"), rs.getString("party_id"), rs.getString("limit_type"),
                Money.ofMinor(ccy, rs.getLong("daily_minor")), hasPending ? Money.ofMinor(ccy, pending) : null,
                instant(rs, "pending_requested_at"), instant(rs, "pending_effective_at"), rs.getString("pending_auth_ref"),
                rs.getString("pending_auth_method"), rs.getBoolean("pending_due"), rs.getLong("version"));
    }
}
