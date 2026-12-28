package com.horus.bap.payments.adapter.out.persistence;

import static com.horus.bap.payments.adapter.out.persistence.JdbcReturnStore.instant;
import static com.horus.bap.payments.adapter.out.persistence.JdbcReturnStore.ts;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.out.AlertStore;
import com.horus.bap.payments.domain.model.PaymentAlert;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcAlertStore implements AlertStore {

    private final JdbcClient jdbc;

    public JdbcAlertStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insert(PaymentAlert a) {
        return jdbc.sql("""
                INSERT INTO pay_alert (tenant_id, alert_id, party_id, kind, source_key, payment_id, account_id, currency, amount_minor,
                    counterparty, reason_code, entry_reference, title, body, created_at)
                VALUES (:t, :id, :p, :k, :src, :pay, :acc, :ccy, :amt, :cp, :rc, :entry, :title, :body, :at) ON CONFLICT DO NOTHING""")
                .param("t", a.tenantId()).param("id", a.alertId()).param("p", a.partyId()).param("k", a.kind().name())
                .param("src", a.sourceKey()).param("pay", a.paymentId()).param("acc", a.accountId())
                .param("ccy", a.amount() == null ? null : a.amount().currency().getCurrencyCode())
                .param("amt", a.amount() == null ? null : a.amount().minorUnits()).param("cp", a.counterparty())
                .param("rc", a.reasonCode()).param("entry", a.entryReference()).param("title", a.title()).param("body", a.body()).param("at", ts(a.createdAt())).update() == 1;
    }

    /**
     * The recall-requested alert is pushed through {@code payments.alert.raised.v1} and kept here, but the customer's alert list of
     * contract 0.20.0 holds money alerts only: a new value of that response enum is a breaking change for oasdiff (CT-02). The list takes
     * the new kind with a contract decision of the architect. The repair-resolved alert (#328) is handled the same way.
     */
    private static final java.util.Set<PaymentAlert.Kind> HIDDEN_FROM_LIST = java.util.EnumSet.of(PaymentAlert.Kind.RECALL_REQUESTED,
            PaymentAlert.Kind.REPAIR_RESOLVED, PaymentAlert.Kind.MANDATE_DEBIT, PaymentAlert.Kind.MANDATE_ENDED);

    /** Named one by one, so a kind stored by a newer version is left out during an update or after a rollback and the list still reads. */
    private static final List<String> LISTED = java.util.EnumSet.complementOf(java.util.EnumSet.copyOf(HIDDEN_FROM_LIST)).stream()
            .map(Enum::name).toList();

    @Override
    public List<PaymentAlert> page(String tenantId, String partyId, String afterCursor, int limit) {
        if (afterCursor == null) {
            return jdbc.sql("""
                    SELECT * FROM pay_alert WHERE tenant_id = :t AND party_id = :p AND kind IN (:listed)
                    ORDER BY created_at DESC, alert_id DESC LIMIT :n""")
                    .param("t", tenantId).param("p", partyId).param("listed", LISTED).param("n", limit + 1).query(JdbcAlertStore::map).list();
        }
        int bar = afterCursor.indexOf('|');
        Instant at = Instant.parse(afterCursor.substring(0, bar));
        String id = afterCursor.substring(bar + 1);
        return jdbc.sql("""
                SELECT * FROM pay_alert WHERE tenant_id = :t AND party_id = :p AND kind IN (:listed) AND (created_at, alert_id) < (:at, :id)
                ORDER BY created_at DESC, alert_id DESC LIMIT :n""")
                .param("t", tenantId).param("p", partyId).param("listed", LISTED).param("at", ts(at)).param("id", id).param("n", limit + 1)
                .query(JdbcAlertStore::map).list();
    }

    private static PaymentAlert map(ResultSet rs, int n) throws SQLException {
        String ccy = rs.getString("currency");
        return new PaymentAlert(rs.getString("tenant_id"), rs.getString("alert_id"), rs.getString("party_id"),
                PaymentAlert.Kind.valueOf(rs.getString("kind")), rs.getString("source_key"), rs.getString("payment_id"),
                rs.getString("account_id"), ccy == null ? null : Money.ofMinor(ccy.trim(), rs.getLong("amount_minor")),
                rs.getString("counterparty"), rs.getString("reason_code"), rs.getString("entry_reference"), rs.getString("title"), rs.getString("body"),
                instant(rs, "created_at"), instant(rs, "read_at"));
    }
}
