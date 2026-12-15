package com.horus.bap.payments.adapter.out.persistence;

import com.horus.bap.payments.application.port.out.ScreeningExemptionStore;
import com.horus.bap.payments.domain.model.ScreeningExemption;
import java.sql.Timestamp;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/** {@code pay_screening_exemption} (V29): append-only, one row per payment. */
public class JdbcScreeningExemptionStore implements ScreeningExemptionStore {

    private final JdbcClient jdbc;

    public JdbcScreeningExemptionStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insert(ScreeningExemption e) {
        return jdbc.sql("""
                INSERT INTO pay_screening_exemption (tenant_id, payment_id, customer_id, debtor_account_id, creditor_account_id, payment_type,
                    screening, rule_id, own_account_products, actor, correlation_id, recorded_at)
                VALUES (:t, :p, :c, :d, :cr, :pt, :s, :r, :prod, :a, :corr, :at)
                ON CONFLICT DO NOTHING""")
                .param("t", e.tenantId()).param("p", e.paymentId()).param("c", e.customerId()).param("d", e.debtorAccountId())
                .param("cr", e.creditorAccountId()).param("pt", e.paymentType()).param("s", e.screening()).param("r", e.ruleId())
                .param("prod", String.join(",", e.ownAccountProducts())).param("a", e.actor()).param("corr", e.correlationId())
                .param("at", Timestamp.from(e.recordedAt())).update() == 1;
    }

    @Override
    public Optional<ScreeningExemption> find(String tenantId, String paymentId) {
        return jdbc.sql("SELECT * FROM pay_screening_exemption WHERE tenant_id = :t AND payment_id = :p")
                .param("t", tenantId).param("p", paymentId).query((rs, n) -> new ScreeningExemption(rs.getString("tenant_id"),
                        rs.getString("payment_id"), rs.getString("customer_id"), rs.getString("debtor_account_id"),
                        rs.getString("creditor_account_id"), rs.getString("payment_type"), rs.getString("screening"), rs.getString("rule_id"),
                        products(rs.getString("own_account_products")), rs.getString("actor"), rs.getString("correlation_id"),
                        rs.getTimestamp("recorded_at").toInstant())).optional();
    }

    private static List<String> products(String csv) {
        return csv == null || csv.isBlank() ? List.of() : Arrays.asList(csv.split(","));
    }
}
