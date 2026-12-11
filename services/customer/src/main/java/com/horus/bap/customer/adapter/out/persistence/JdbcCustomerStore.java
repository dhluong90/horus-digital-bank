package com.horus.bap.customer.adapter.out.persistence;

import com.horus.bap.commons.money.Money;
import com.horus.bap.customer.application.port.out.CustomerStore;
import com.horus.bap.customer.domain.model.AccountRelationship;
import com.horus.bap.customer.domain.model.Alert;
import com.horus.bap.customer.domain.model.Party;
import com.horus.bap.customer.domain.model.Payee;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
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

    @Override
    public Optional<AccountRelationship> accountRelationship(String tenantId, String partyId, String accountId) {
        return jdbc.sql("SELECT * FROM cus_account_relationship WHERE tenant_id = ? AND party_id = ? AND account_id = ?")
                .params(tenantId, partyId, accountId)
                .query(JdbcCustomerStore::mapRelationship)
                .optional();
    }

    @Override
    public List<AccountRelationship> accountRelationshipsOfParty(String tenantId, String partyId) {
        return jdbc.sql("SELECT * FROM cus_account_relationship WHERE tenant_id = ? AND party_id = ? ORDER BY account_id")
                .params(tenantId, partyId)
                .query(JdbcCustomerStore::mapRelationship)
                .list();
    }

    @Override
    public List<Payee> payeesOfParty(String tenantId, String partyId) {
        return jdbc.sql("SELECT * FROM cus_payee WHERE tenant_id = ? AND party_id = ? ORDER BY payee_id")
                .params(tenantId, partyId)
                .query(JdbcCustomerStore::mapPayee)
                .list();
    }

    @Override
    public Optional<Payee> payee(String tenantId, String payeeId) {
        return jdbc.sql("SELECT * FROM cus_payee WHERE tenant_id = ? AND payee_id = ?")
                .params(tenantId, payeeId)
                .query(JdbcCustomerStore::mapPayee)
                .optional();
    }

    @Override
    public Optional<Payee> payeeOfParty(String tenantId, String partyId, String payeeId) {
        return jdbc.sql("SELECT * FROM cus_payee WHERE tenant_id = ? AND party_id = ? AND payee_id = ?")
                .params(tenantId, partyId, payeeId)
                .query(JdbcCustomerStore::mapPayee)
                .optional();
    }

    @Override
    public long countPayees(String tenantId, String partyId) {
        return jdbc.sql("SELECT count(*) FROM cus_payee WHERE tenant_id = ? AND party_id = ?")
                .params(tenantId, partyId).query(Long.class).single();
    }

    @Override
    public boolean insertPayee(Payee p, String targetKey) {
        return jdbc.sql("""
                        INSERT INTO cus_payee (tenant_id, payee_id, party_id, name, account_id, bank_code, proxy_type, proxy_value,
                                               third_party, added_at, target_key, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT DO NOTHING
                        """)
                .params(p.tenantId(), p.payeeId(), p.partyId(), p.name(), p.accountId(), p.bankCode(), p.proxyType(), p.proxyValue(),
                        p.thirdParty(), Timestamp.from(p.addedAt()), targetKey, Timestamp.from(p.addedAt()))
                .update() == 1;
    }

    @Override
    public boolean renamePayee(String tenantId, String partyId, String payeeId, String name, java.time.Instant at) {
        return jdbc.sql("UPDATE cus_payee SET name = ?, updated_at = ? WHERE tenant_id = ? AND party_id = ? AND payee_id = ?")
                .params(name, Timestamp.from(at), tenantId, partyId, payeeId).update() == 1;
    }

    @Override
    public boolean deletePayee(String tenantId, String partyId, String payeeId) {
        return jdbc.sql("DELETE FROM cus_payee WHERE tenant_id = ? AND party_id = ? AND payee_id = ?")
                .params(tenantId, partyId, payeeId).update() == 1;
    }

    @Override
    public boolean markPayeePaid(String tenantId, String partyId, String payeeId, java.time.Instant at) {
        return jdbc.sql("""
                        UPDATE cus_payee SET first_paid_at = ?, updated_at = ?
                        WHERE tenant_id = ? AND party_id = ? AND payee_id = ? AND first_paid_at IS NULL
                        """)
                .params(Timestamp.from(at), Timestamp.from(at), tenantId, partyId, payeeId).update() == 1;
    }

    @Override
    public void appendPayeeAudit(String tenantId, String auditId, String payeeId, String partyId, String action, String detail,
                                 String authorisationRef, String authMethod, String actor, String correlationId, java.time.Instant at) {
        jdbc.sql("""
                        INSERT INTO cus_payee_audit (tenant_id, audit_id, payee_id, party_id, action, detail, authorisation_ref,
                                                     auth_method, actor, correlation_id, occurred_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .params(tenantId, auditId, payeeId, partyId, action, detail, authorisationRef, authMethod, actor, correlationId,
                        Timestamp.from(at))
                .update();
    }

    @Override
    public void insertAlert(Alert a) {
        jdbc.sql("""
                        INSERT INTO cus_alert (tenant_id, alert_id, party_id, channel, event, template, message,
                                               amount_minor, currency, payee_name_masked, reference, status,
                                               provider_notification_id, sent_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .params(a.tenantId(), a.alertId(), a.partyId(), a.channel(), a.event(), a.template(), a.message(),
                        a.amount() == null ? null : a.amount().minorUnits(),
                        a.amount() == null ? null : a.amount().currency().getCurrencyCode(),
                        a.payeeNameMasked(), a.reference(), a.status().name(), a.providerNotificationId(),
                        a.sentAt() == null ? null : Timestamp.from(a.sentAt()))
                .update();
    }

    @Override
    public List<Alert> alertsOfParty(String tenantId, String partyId) {
        return jdbc.sql("SELECT * FROM cus_alert WHERE tenant_id = ? AND party_id = ? ORDER BY created_at")
                .params(tenantId, partyId)
                .query(JdbcCustomerStore::mapAlert)
                .list();
    }

    private static Party mapParty(ResultSet rs, int n) throws SQLException {
        return new Party(rs.getString("tenant_id"), rs.getString("party_id"), rs.getString("full_name"),
                rs.getString("status"), rs.getString("kyc_state"), rs.getString("segment"),
                rs.getBoolean("restricted"), rs.getString("channel"), rs.getString("mobile"), rs.getString("email"));
    }

    private static AccountRelationship mapRelationship(ResultSet rs, int n) throws SQLException {
        return new AccountRelationship(rs.getString("tenant_id"), rs.getString("party_id"),
                rs.getString("account_id"), true, rs.getString("relationship_type"),
                rs.getString("mandate_type"), rs.getBoolean("can_debit"));
    }

    private static Payee mapPayee(ResultSet rs, int n) throws SQLException {
        Timestamp added = rs.getTimestamp("added_at");
        Timestamp paid = rs.getTimestamp("first_paid_at");
        return new Payee(rs.getString("tenant_id"), rs.getString("payee_id"), rs.getString("party_id"),
                rs.getString("name"), rs.getString("account_id"), rs.getString("bank_code"),
                rs.getString("proxy_type"), rs.getString("proxy_value"), rs.getBoolean("third_party"),
                added == null ? null : added.toInstant(), paid == null ? null : paid.toInstant());
    }

    private static Alert mapAlert(ResultSet rs, int n) throws SQLException {
        long amountMinor = rs.getLong("amount_minor");
        String currency = rs.getString("currency");
        Money amount = (rs.wasNull() || currency == null) ? null : Money.ofMinor(currency.trim(), amountMinor);
        Timestamp sent = rs.getTimestamp("sent_at");
        return new Alert(rs.getString("tenant_id"), rs.getString("alert_id"), rs.getString("party_id"),
                rs.getString("channel"), rs.getString("event"), rs.getString("template"),
                rs.getString("message"), amount, rs.getString("payee_name_masked"),
                rs.getString("reference"), Alert.Status.valueOf(rs.getString("status")),
                rs.getString("provider_notification_id"), sent == null ? null : sent.toInstant());
    }
}
