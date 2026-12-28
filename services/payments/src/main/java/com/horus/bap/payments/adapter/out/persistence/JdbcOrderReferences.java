package com.horus.bap.payments.adapter.out.persistence;

import static com.horus.bap.payments.adapter.out.persistence.JdbcReturnStore.instant;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.out.OrderReferences;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Read-only joins of our orders to core references (#322). The customer is part of every query. */
public class JdbcOrderReferences implements OrderReferences {

    private static final String COLUMNS = """
            o.payment_id, o.payment_type, o.status, o.remittance_info, o.hub_reference, o.end_to_end_id,
            o.debtor_account_id, o.currency, o.amount_minor, o.created_at, o.settled_at, o.uetr, o.hub_pending,
            CASE WHEN o.creditor->>'kind' = 'ACCOUNT' THEN o.creditor->>'accountNumber' END AS creditor_account_id""";

    private final JdbcClient jdbc;
    private final ZoneId zone;

    public JdbcOrderReferences(JdbcClient jdbc, ZoneId zone) {
        this.jdbc = jdbc;
        this.zone = zone;
    }

    @Override
    public Map<String, Brief> byReference(String tenantId, String partyId, Collection<String> references) {
        Map<String, Brief> out = new LinkedHashMap<>();
        if (references.isEmpty()) {
            return out;
        }
        for (Row r : jdbc.sql("SELECT " + COLUMNS + ", o.hub_reference AS ref FROM pay_order o WHERE o.tenant_id = :t AND o.party_id = :p "
                + "AND o.api_version = 2 AND o.hub_reference IN (:refs)")
                .param("t", tenantId).param("p", partyId).param("refs", references).query(JdbcOrderReferences::row).list()) {
            out.put(r.ref(), r.brief());
        }
        for (Row r : jdbc.sql("SELECT " + COLUMNS + ", r.return_reference AS ref FROM pay_order o JOIN pay_order_return r "
                + "ON r.tenant_id = o.tenant_id AND r.payment_id = o.payment_id WHERE o.tenant_id = :t AND o.party_id = :p "
                + "AND r.return_reference IN (:refs)")
                .param("t", tenantId).param("p", partyId).param("refs", references).query(JdbcOrderReferences::row).list()) {
            out.putIfAbsent(r.ref(), r.brief());
        }
        return out;
    }

    @Override
    public List<Brief> inProgress(String tenantId, String partyId, String accountId, int limit) {
        return jdbc.sql("SELECT " + COLUMNS + ", o.hub_reference AS ref FROM pay_order o WHERE o.tenant_id = :t AND o.party_id = :p "
                + "AND o.api_version = 2 AND o.debtor_account_id = :a AND o.status IN ('AUTHORISED', 'ROUTED', 'SENT', 'UNKNOWN') "
                + "ORDER BY o.created_at DESC, o.payment_id DESC LIMIT :n")
                .param("t", tenantId).param("p", partyId).param("a", accountId).param("n", limit)
                .query(JdbcOrderReferences::row).list().stream().map(Row::brief).toList();
    }

    /** A payment for a later date stands on that date; one that ended before it, where it ended. */
    @Override
    public List<NotSent> notSent(String tenantId, String partyId, String accountId, Position before, Instant from, Set<String> notConfirmed,
                                 int limit) {
        return jdbc.sql("SELECT * FROM (SELECT " + COLUMNS + ", o.hub_reference AS ref, GREATEST(o.created_at, LEAST("
                + "COALESCE(o.requested_execution_date::timestamp AT TIME ZONE :zone, o.created_at), o.updated_at)) AS at FROM pay_order o "
                + "WHERE o.tenant_id = :t AND o.party_id = :p AND o.api_version = 2 AND o.debtor_account_id = :a "
                + "AND o.status IN ('REJECTED', 'BLOCKED', 'FAILED') AND (o.reason_code IS NULL OR o.reason_code NOT IN (:reasons))) n "
                + "WHERE n.at >= :from AND (n.at, n.payment_id) < (:beforeAt, :beforeId) ORDER BY n.at DESC, n.payment_id DESC LIMIT :n")
                .param("zone", zone.getId()).param("t", tenantId).param("p", partyId).param("a", accountId).param("reasons", notConfirmed)
                .param("from", Timestamp.from(from)).param("beforeAt", Timestamp.from(before.at())).param("beforeId", before.paymentId())
                .param("n", limit).query((rs, n) -> new NotSent(instant(rs, "at"), row(rs, n).brief())).list();
    }

    private record Row(String ref, Brief brief) {
    }

    private static Row row(ResultSet rs, int n) throws SQLException {
        Brief b = new Brief(rs.getString("payment_id"), rs.getString("payment_type"), rs.getString("status"),
                null, rs.getString("remittance_info"), rs.getString("hub_reference"),
                rs.getString("end_to_end_id"), rs.getString("debtor_account_id"),
                Money.ofMinor(rs.getString("currency").trim(), rs.getLong("amount_minor")), instant(rs, "created_at"),
                instant(rs, "settled_at"), rs.getString("uetr"), rs.getBoolean("hub_pending"), rs.getString("creditor_account_id"));
        return new Row(rs.getString("ref"), b);
    }
}
