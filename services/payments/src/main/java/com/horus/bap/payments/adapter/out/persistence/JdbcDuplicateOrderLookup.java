package com.horus.bap.payments.adapter.out.persistence;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.out.DuplicateOrderLookup;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * One query, tenant first in every predicate. The payee of an order is one key: kind, bank code and account number for an account,
 * or the proxy type and the real proxy value the confirmed lookup resolved for a PayNow or QR payment (the stored creditor keeps
 * only a masked value, which two different mobile numbers can share).
 */
public class JdbcDuplicateOrderLookup implements DuplicateOrderLookup {

    private static final String PAYEE_KEY = """
            CASE WHEN o.creditor->>'kind' = 'PROXY'
                 THEN 'PROXY:' || coalesce(l.proxy_type, '') || ':' || coalesce(l.proxy_value, o.creditor->>'proxyLookupId')
                 ELSE coalesce(o.creditor->>'kind', 'ACCOUNT') || ':' || coalesce(upper(o.creditor->>'bankCode'), '') || ':'
                      || o.creditor_account_id
            END""";

    private static final String SQL = """
            WITH me AS (
                SELECT o.tenant_id, o.payment_id, o.party_id, o.debtor_account_id, o.payment_type, o.amount_minor, o.currency,
                       o.created_at, %1$s AS payee_key
                  FROM pay_order o
                  LEFT JOIN pay_proxy_lookup l ON l.tenant_id = o.tenant_id AND l.lookup_id = o.creditor->>'proxyLookupId'
                 WHERE o.tenant_id = :tenant AND o.payment_id = :payment)
            SELECT e.payment_id, e.payment_type, e.amount_minor, e.currency, e.payee_name, e.created_at
              FROM me
              JOIN (SELECT o.tenant_id, o.payment_id, o.party_id, o.debtor_account_id, o.payment_type, o.amount_minor, o.currency,
                           o.status, o.created_at, %1$s AS payee_key,
                           coalesce(o.creditor_display_name, o.creditor->>'name') AS payee_name
                      FROM pay_order o
                      LEFT JOIN pay_proxy_lookup l ON l.tenant_id = o.tenant_id AND l.lookup_id = o.creditor->>'proxyLookupId'
                     WHERE o.tenant_id = :tenant) e
                ON e.tenant_id = me.tenant_id AND e.party_id = me.party_id AND e.debtor_account_id = me.debtor_account_id
               AND e.payment_type = me.payment_type AND e.amount_minor = me.amount_minor AND e.currency = me.currency
               AND e.payee_key = me.payee_key
             WHERE e.payment_id <> me.payment_id AND e.status IN (:states) AND e.created_at >= :since AND (e.created_at < me.created_at OR (e.created_at = me.created_at AND e.payment_id < me.payment_id))
             ORDER BY e.created_at DESC, e.payment_id DESC
             LIMIT 1""".formatted(PAYEE_KEY);

    private final JdbcClient jdbc;

    public JdbcDuplicateOrderLookup(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Row> newestRepeat(String tenantId, String paymentId, Instant since, Collection<String> countedStates) {
        return jdbc.sql(SQL).param("tenant", tenantId).param("payment", paymentId).param("since", Timestamp.from(since))
                .param("states", countedStates)
                .query((rs, n) -> new Row(rs.getString("payment_id"), rs.getString("payment_type"),
                        Money.ofMinor(rs.getString("currency").trim(), rs.getLong("amount_minor")), rs.getString("payee_name"),
                        rs.getTimestamp("created_at").toInstant()))
                .optional();
    }
}
