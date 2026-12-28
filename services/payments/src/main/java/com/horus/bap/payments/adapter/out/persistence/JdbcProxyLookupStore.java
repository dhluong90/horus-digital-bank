package com.horus.bap.payments.adapter.out.persistence;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.domain.model.QrFacts;
import com.horus.bap.payments.application.port.out.ProxyLookupStore;
import com.horus.bap.payments.domain.model.ProxyLookup;
import com.horus.bap.payments.domain.model.ProxyLookupStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcProxyLookupStore implements ProxyLookupStore {

    private final JdbcClient jdbc;

    public JdbcProxyLookupStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(ProxyLookup l) {
        jdbc.sql("""
            INSERT INTO pay_proxy_lookup (
                tenant_id, lookup_id, party_id, method, proxy_type, proxy_value, bank_code, account_number,
                payee_name_masked, on_us, status, expires_at, created_at, confirmed_at, hub_lookup_id,
                qr_resolved_method, qr_merchant_name, qr_currency, qr_amount_minor, qr_reference, payee_name_registered
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """)
            .params(
                l.tenantId(),
                l.lookupId(),
                l.partyId(),
                l.method(),
                l.proxyType(),
                l.proxyValue(),
                l.bankCode(),
                l.accountNumber(),
                l.payeeNameMasked(),
                l.onUs(),
                l.status().name(),
                Timestamp.from(l.expiresAt()),
                Timestamp.from(l.createdAt()),
                l.confirmedAt() == null ? null : Timestamp.from(l.confirmedAt()),
                l.hubLookupId(),
                l.qr() == null ? null : l.qr().resolvedMethod(),
                l.qr() == null ? null : l.qr().merchantName(),
                l.qr() == null || l.qr().amount() == null ? null : l.qr().amount().currency().getCurrencyCode(),
                l.qr() == null || l.qr().amount() == null ? null : l.qr().amount().minorUnits(),
                l.qr() == null ? null : l.qr().reference(),
                l.payeeNameRegistered()
            )
            .update();
    }

    @Override
    public Optional<ProxyLookup> find(String tenantId, String lookupId) {
        return jdbc.sql("SELECT * FROM pay_proxy_lookup WHERE tenant_id = ? AND lookup_id = ?")
            .params(tenantId, lookupId)
            .query(JdbcProxyLookupStore::map)
            .optional();
    }

    @Override
    public Optional<ProxyLookup> findForUpdate(String tenantId, String lookupId) {
        return jdbc.sql("SELECT * FROM pay_proxy_lookup WHERE tenant_id = ? AND lookup_id = ? FOR UPDATE")
            .params(tenantId, lookupId)
            .query(JdbcProxyLookupStore::map)
            .optional();
    }

    @Override
    public void update(ProxyLookup l) {
        jdbc.sql("""
            UPDATE pay_proxy_lookup
               SET status = ?, confirmed_at = ?
             WHERE tenant_id = ? AND lookup_id = ?
            """)
            .params(
                l.status().name(),
                l.confirmedAt() == null ? null : Timestamp.from(l.confirmedAt()),
                l.tenantId(),
                l.lookupId()
            )
            .update();
    }

    @Override
    public void renew(String tenantId, String lookupId, String hubLookupId, Instant expiresAt) {
        jdbc.sql("UPDATE pay_proxy_lookup SET hub_lookup_id = ?, expires_at = ? WHERE tenant_id = ? AND lookup_id = ?")
            .params(hubLookupId, Timestamp.from(expiresAt), tenantId, lookupId)
            .update();
    }

    static ProxyLookup map(ResultSet rs, int n) throws SQLException {
        Timestamp confirmed = rs.getTimestamp("confirmed_at");
        return new ProxyLookup(
            rs.getString("tenant_id"),
            rs.getString("lookup_id"),
            rs.getString("party_id"),
            rs.getString("method"),
            rs.getString("proxy_type"),
            rs.getString("proxy_value"),
            rs.getString("bank_code"),
            rs.getString("account_number"),
            rs.getString("payee_name_masked"),
            rs.getBoolean("on_us"),
            ProxyLookupStatus.valueOf(rs.getString("status")),
            rs.getTimestamp("expires_at").toInstant(),
            rs.getTimestamp("created_at").toInstant(),
            confirmed == null ? null : confirmed.toInstant(),
            rs.getString("hub_lookup_id"),
            qr(rs),
            rs.getString("payee_name_registered")
        );
    }

    private static QrFacts qr(ResultSet rs) throws SQLException {
        String method = rs.getString("qr_resolved_method");
        if (method == null) {
            return null;
        }
        String currency = rs.getString("qr_currency");
        long minor = rs.getLong("qr_amount_minor");
        Money amount = currency == null ? null : Money.ofMinor(currency.trim(), minor);
        return new QrFacts(method, rs.getString("qr_merchant_name"), amount, rs.getString("qr_reference"));
    }
}
