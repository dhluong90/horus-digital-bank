package com.horus.bap.payments.adapter.out.persistence;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.out.OrderStore;
import com.horus.bap.payments.domain.model.OrderStatus;
import com.horus.bap.payments.domain.model.PaymentOrder;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcOrderStore implements OrderStore {

    private final JdbcClient jdbc;

    public JdbcOrderStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(PaymentOrder o) {
        // created_at is the database clock (transaction start), the same clock that stamps the order's outbox events (#332)
        jdbc.sql("INSERT INTO pay_order (tenant_id, payment_id, payment_type, party_id, debtor_account_id, creditor_account_id, "
                        + "amount_minor, currency, remittance_info, end_to_end_id, uetr, status, business_date, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now())")
                .params(o.tenantId(), o.paymentId(), o.paymentType(), o.partyId(), o.debtorAccountId(), o.creditorAccountId(),
                        o.amount().minorUnits(), o.amount().currency().getCurrencyCode(), o.remittanceInformation(), o.endToEndId(),
                        o.uetr(), o.status().name(), java.sql.Date.valueOf(o.businessDate()))
                .update();
    }

    @Override
    public Optional<PaymentOrder> find(String tenantId, String paymentId) {
        return jdbc.sql("SELECT * FROM pay_order WHERE tenant_id = ? AND payment_id = ?").params(tenantId, paymentId)
                .query(JdbcOrderStore::map).optional();
    }

    @Override
    public Optional<PaymentOrder> findForUpdate(String tenantId, String paymentId) {
        return jdbc.sql("SELECT * FROM pay_order WHERE tenant_id = ? AND payment_id = ? FOR UPDATE").params(tenantId, paymentId)
                .query(JdbcOrderStore::map).optional();
    }

    @Override
    public void update(PaymentOrder o) {
        jdbc.sql("UPDATE pay_order SET status = ?, hold_id = ?, journal_id = ?, reason_code = ?, reason_message = ?, "
                        + "completed_at = ?, authorised_at = ?, authorisation_ref = ?, auth_method = ? "
                        + "WHERE tenant_id = ? AND payment_id = ?")
                .params(o.status().name(), o.holdId(), o.journalId(), o.reasonCode(), o.reasonMessage(),
                        o.completedAt() == null ? null : Timestamp.from(o.completedAt()),
                        o.authorisedAt() == null ? null : Timestamp.from(o.authorisedAt()),
                        o.authorisationRef(), o.authMethod(), o.tenantId(), o.paymentId())
                .update();
    }

    @Override
    public Money liveTotal(String tenantId, String partyId, String paymentType, LocalDate businessDate, String currency) {
        long minor = jdbc.sql("SELECT COALESCE(SUM(amount_minor), 0) FROM pay_order WHERE tenant_id = ? AND party_id = ? "
                        + "AND payment_type = ? AND business_date = ? AND currency = ? "
                        + "AND status IN ('CREATED', 'INITIATED', 'PENDING_REVIEW', 'PENDING_AUTH', 'RESERVED', 'SCHEDULED', 'SENT', 'UNKNOWN', 'COMPLETED')")
                .params(tenantId, partyId, paymentType, java.sql.Date.valueOf(businessDate), currency).query(Long.class).single();
        return Money.ofMinor(currency, minor);
    }

    private static PaymentOrder map(ResultSet rs, int n) throws SQLException {
        Timestamp completed = rs.getTimestamp("completed_at");
        Timestamp authorised = rs.getTimestamp("authorised_at");
        return new PaymentOrder(rs.getString("tenant_id"), rs.getString("payment_id"), rs.getString("payment_type"),
                rs.getString("party_id"), rs.getString("debtor_account_id"), rs.getString("creditor_account_id"),
                Money.ofMinor(rs.getString("currency").trim(), rs.getLong("amount_minor")), rs.getString("remittance_info"),
                rs.getString("end_to_end_id"), rs.getString("uetr"), OrderStatus.valueOf(rs.getString("status")),
                rs.getDate("business_date").toLocalDate(), rs.getString("hold_id"), rs.getString("journal_id"),
                rs.getString("reason_code"), rs.getString("reason_message"), rs.getTimestamp("created_at").toInstant(),
                completed == null ? null : completed.toInstant(),
                authorised == null ? null : authorised.toInstant(),
                rs.getString("authorisation_ref"), rs.getString("auth_method"));
    }
}
