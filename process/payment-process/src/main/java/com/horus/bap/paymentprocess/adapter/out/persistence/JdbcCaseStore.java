package com.horus.bap.paymentprocess.adapter.out.persistence;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.out.BillReferenceCipher;
import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.domain.model.CaseStatus;
import com.horus.bap.paymentprocess.domain.model.LimitDecision;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

public class JdbcCaseStore implements CaseStore {

    private static final TypeReference<Map<String, Integer>> ATTEMPTS_TYPE = new TypeReference<>() {};
    private static final TypeReference<Map<String, String>> RESERVATIONS_TYPE = new TypeReference<>() {};
    private static final TypeReference<Map<String, Object>> RESULT_TYPE = new TypeReference<>() {};
    private static final TypeReference<Map<String, String>> ATTRS_TYPE = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    private final BillReferenceCipher cipher;

    /** @param cipher seals the bill reference of a case (#310); it can be a card number, so it never reaches the table in clear */
    public JdbcCaseStore(JdbcClient jdbc, ObjectMapper json, BillReferenceCipher cipher) {
        this.jdbc = jdbc;
        this.json = json;
        this.cipher = cipher;
    }

    @Override
    public void insert(PaymentCase c) {
        jdbc.sql("INSERT INTO prc_payment_case (tenant_id, payment_id, customer_id, payment_type, debtor_account_id, "
                        + "creditor_account_id, amount_minor, currency, remittance_info, end_to_end_id, uetr, status, created_at, "
                        + "stage, profile_version, attempts, reservations, limit_result, reserve_result, screen_result, "
                        + "creditor_bank_code, creditor_name, payee_id, proxy_lookup_id, qr_ref, device_id, attrs) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(c.tenantId(), c.paymentId(), c.customerId(), c.paymentType(), c.debtorAccountId(), c.creditorAccountId(),
                        c.amount().minorUnits(), c.amount().currency().getCurrencyCode(), c.remittanceInformation(), c.endToEndId(),
                        c.uetr(), c.status().name(), Timestamp.from(c.createdAt()), c.stage(), c.profileVersion(),
                        writeJson(c.attempts()), writeJson(c.reservations()), writeJson(c.limit()),
                        writeJson(c.reserve()), writeJson(c.screen()), c.creditorBankCode(), c.creditorName(), c.payeeId(), c.proxyLookupId(), c.qrRef(), c.deviceId(), writeJson(sealedAttrs(c)))
                .update();
    }

    @Override
    public Optional<PaymentCase> find(String tenantId, String paymentId) {
        return jdbc.sql("SELECT * FROM prc_payment_case WHERE tenant_id = ? AND payment_id = ?").params(tenantId, paymentId)
                .query(this::map).optional();
    }

    @Override
    public void update(PaymentCase c) {
        LimitDecision d = c.limitDecision();
        jdbc.sql("UPDATE prc_payment_case SET status = ?, reason_code = ?, reason_message = ?, limit_rule_set = ?, "
                        + "limit_rule_version = ?, limit_outcome = ?, limit_rule_id = ?, limit_daily_minor = ?, limit_used_minor = ?, limit_resets_at = ?, "
                        + "limit_per_payment_minor = ?, limit_sendable_minor = ?, limit_own = ?, "
                        + "hold_id = ?, journal_id = ?, completed_at = ?, stage = ?, profile_version = ?, attempts = ?, "
                        + "reservations = ?, limit_result = ?, reserve_result = ?, screen_result = ?, opens_at = ? "
                        + "WHERE tenant_id = ? AND payment_id = ?")
                .params(c.status().name(), c.reasonCode(), c.reasonMessage(), d == null ? null : d.ruleSet(),
                        d == null ? null : d.ruleSetVersion(), d == null ? null : d.outcome(), d == null ? null : d.ruleId(),
                        d == null || d.detail() == null ? null : d.detail().daily().minorUnits(),
                        d == null || d.detail() == null ? null : d.detail().usedToday().minorUnits(),
                        d == null || d.detail() == null ? null : Timestamp.from(d.detail().resetsAt()),
                        d == null || d.detail() == null || d.detail().perPayment() == null ? null : d.detail().perPayment().minorUnits(),
                        d == null || d.detail() == null || d.detail().sendable() == null ? null : d.detail().sendable().minorUnits(),
                        d == null || d.detail() == null ? null : d.detail().ownLimit(),
                        c.holdId(), c.journalId(), c.completedAt() == null ? null : Timestamp.from(c.completedAt()),
                        c.stage(), c.profileVersion(), writeJson(c.attempts()), writeJson(c.reservations()),
                        writeJson(c.limit()), writeJson(c.reserve()), writeJson(c.screen()),
                        c.opensAt() == null ? null : Timestamp.from(c.opensAt()), c.tenantId(), c.paymentId())
                .update();
        if (c.isFinished() && SEALED_KEYS.stream().anyMatch(c.attrs()::containsKey)) {
            // The case ended: the reference and the overseas creditor are no longer needed anywhere (#310, #334), so the sealed copies go with it.
            Map<String, String> kept = new LinkedHashMap<>(c.attrs());
            SEALED_KEYS.forEach(kept::remove);
            jdbc.sql("UPDATE prc_payment_case SET attrs = ? WHERE tenant_id = ? AND payment_id = ?")
                    .params(writeJson(kept), c.tenantId(), c.paymentId()).update();
        }
    }

    /** The attributes that are personal data: sealed while the case is open, deleted when it ends. */
    private static final java.util.List<String> SEALED_KEYS = java.util.List.of(PaymentCase.BILL_REFERENCE, PaymentCase.OVERSEAS_PAYLOAD);

    private Map<String, String> sealedAttrs(PaymentCase c) {
        Map<String, String> out = new LinkedHashMap<>(c.attrs());
        for (String key : SEALED_KEYS) {
            String value = c.attrs().get(key);
            if (value == null) {
                continue;
            }
            if (c.isFinished()) {
                out.remove(key);
            } else {
                out.put(key, cipher.isSealed(value) ? value : cipher.seal(c.tenantId(), c.paymentId(), value));
            }
        }
        return out;
    }

    private Map<String, String> openedAttrs(String tenantId, String paymentId, Map<String, String> stored) {
        Map<String, String> opened = null;
        for (String key : SEALED_KEYS) {
            String sealed = stored.get(key);
            if (sealed == null || !cipher.isSealed(sealed)) {
                continue;
            }
            if (opened == null) {
                opened = new LinkedHashMap<>(stored);
            }
            opened.put(key, cipher.open(tenantId, paymentId, sealed));
        }
        return opened == null ? stored : opened;
    }

    @Override
    public void changeAmount(String tenantId, String paymentId, Money amount) {
        jdbc.sql("UPDATE prc_payment_case SET amount_minor = ? WHERE tenant_id = ? AND payment_id = ? AND currency = ? AND amount_minor <> ?")
                .params(amount.minorUnits(), tenantId, paymentId, amount.currency().getCurrencyCode(), amount.minorUnits()).update();
    }

    @Override
    public void setInstanceId(String tenantId, String paymentId, String instanceId) {
        jdbc.sql("UPDATE prc_payment_case SET instance_id = ? WHERE tenant_id = ? AND payment_id = ?")
                .params(instanceId, tenantId, paymentId).update();
    }

    @Override
    public Money liveTotalSince(String tenantId, String customerId, String currency, java.time.Instant since,
                                java.util.Collection<String> exemptTypes, String excludePaymentId) {
        // Pending and completed cases count; a rejected one never moved money. The exempt types are the customer's own accounts.
        String notExempt = exemptTypes.isEmpty() ? "" : " AND payment_type NOT IN (" + String.join(", ", java.util.Collections.nCopies(exemptTypes.size(), "?")) + ")";
        java.util.List<Object> args = new java.util.ArrayList<>(java.util.List.of(tenantId, customerId, currency, Timestamp.from(since), excludePaymentId));
        args.addAll(exemptTypes);
        long minor = jdbc.sql("SELECT COALESCE(SUM(amount_minor), 0) FROM prc_payment_case WHERE tenant_id = ? AND customer_id = ? "
                        + "AND currency = ? AND created_at >= ? AND payment_id <> ? AND status IN ('PENDING', 'COMPLETED')" + notExempt)
                .params(args).query(Long.class).single();
        return Money.ofMinor(currency, minor);
    }

    @Override
    public int countSince(String tenantId, String customerId, java.time.Instant since, java.util.Collection<String> exemptTypes,
                          String excludePaymentId) {
        String notExempt = exemptTypes.isEmpty() ? "" : " AND payment_type NOT IN (" + String.join(", ", java.util.Collections.nCopies(exemptTypes.size(), "?")) + ")";
        java.util.List<Object> args = new java.util.ArrayList<>(java.util.List.of(tenantId, customerId, Timestamp.from(since), excludePaymentId));
        args.addAll(exemptTypes);
        return jdbc.sql("SELECT count(*) FROM prc_payment_case WHERE tenant_id = ? AND customer_id = ? AND created_at >= ? "
                        + "AND payment_id <> ?" + notExempt).params(args).query(Integer.class).single();
    }

    private String writeJson(Map<String, ?> map) {
        return json.writeValueAsString(map == null ? Map.of() : map);
    }

    private <V> Map<String, V> readJson(String raw, TypeReference<Map<String, V>> type) {
        if (raw == null || raw.isBlank()) {
            return Map.of();
        }
        return json.readValue(raw, type);
    }

    private static LimitDecision.Detail detail(ResultSet rs) throws SQLException {
        long daily = rs.getLong("limit_daily_minor");
        if (rs.wasNull()) {
            return null;
        }
        String currency = rs.getString("currency");
        return new LimitDecision.Detail(Money.ofMinor(currency, daily), Money.ofMinor(currency, rs.getLong("limit_used_minor")),
                rs.getTimestamp("limit_resets_at").toInstant(), optional(rs, "limit_per_payment_minor", currency),
                optional(rs, "limit_sendable_minor", currency), rs.getBoolean("limit_own"));
    }

    private static Money optional(ResultSet rs, String column, String currency) throws SQLException {
        long minor = rs.getLong(column);
        return rs.wasNull() ? null : Money.ofMinor(currency, minor);
    }

    private PaymentCase map(ResultSet rs, int row) throws SQLException {
        LimitDecision d = rs.getString("limit_outcome") == null ? null
                : new LimitDecision(rs.getString("limit_rule_set"), rs.getInt("limit_rule_version"), rs.getString("limit_outcome"),
                        rs.getString("limit_rule_id"), detail(rs));
        Timestamp done = rs.getTimestamp("completed_at");
        return new PaymentCase(rs.getString("tenant_id"), rs.getString("payment_id"), rs.getString("customer_id"),
                rs.getString("payment_type"), rs.getString("debtor_account_id"), rs.getString("creditor_account_id"),
                Money.ofMinor(rs.getString("currency"), rs.getLong("amount_minor")), rs.getString("remittance_info"),
                rs.getString("end_to_end_id"), rs.getString("uetr"), CaseStatus.valueOf(rs.getString("status")),
                rs.getString("reason_code"), rs.getString("reason_message"), d, rs.getString("instance_id"), rs.getString("hold_id"),
                rs.getString("journal_id"), rs.getTimestamp("created_at").toInstant(), done == null ? null : done.toInstant(),
                rs.getString("stage"), rs.getInt("profile_version"),
                readJson(rs.getString("attempts"), ATTEMPTS_TYPE),
                readJson(rs.getString("reservations"), RESERVATIONS_TYPE),
                readJson(rs.getString("limit_result"), RESULT_TYPE),
                readJson(rs.getString("reserve_result"), RESULT_TYPE),
                readJson(rs.getString("screen_result"), RESULT_TYPE),
                rs.getString("creditor_bank_code"), rs.getString("creditor_name"), rs.getString("payee_id"),
                rs.getString("proxy_lookup_id"), rs.getString("qr_ref"), rs.getString("device_id"),
                rs.getTimestamp("opens_at") == null ? null : rs.getTimestamp("opens_at").toInstant(),
                openedAttrs(rs.getString("tenant_id"), rs.getString("payment_id"), readJson(rs.getString("attrs"), ATTRS_TYPE)));
    }
}
