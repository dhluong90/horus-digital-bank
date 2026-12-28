package com.horus.bap.payments.adapter.out.persistence;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.domain.model.v2.HubStatus;
import com.horus.bap.payments.domain.model.v2.OrderStateV2;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import com.horus.bap.payments.domain.model.v2.SubmissionV2;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** Payment Orders v2 in {@code pay_order}. A v1 row reads as a v2 order with its state mapped (ADR-0008). */
public class JdbcOrderV2Store implements OrderV2Store {

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() { };
    private static final String NOT_COUNTED = "('REJECTED', 'BLOCKED', 'EXPIRED', 'FAILED', 'RETURNED')";

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public JdbcOrderV2Store(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public void insert(PaymentOrderV2 o, String debtorName) {
        // created_at is the database clock (transaction start), the same clock that stamps the order's outbox events (#332)
        try {
            jdbc.sql("INSERT INTO pay_order (tenant_id, payment_id, payment_type, party_id, debtor_account_id, creditor_account_id, "
                        + "amount_minor, currency, remittance_info, end_to_end_id, uetr, status, business_date, created_at, updated_at, "
                        + "api_version, payee_id, debtor_name, creditor, creditor_reference, requested_execution_date, "
                        + "authorisation_ref, auth_method, signed_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now(), now(), 2, ?, ?, ?::jsonb, ?, ?, ?, ?, ?)")
                .params(o.tenantId(), o.paymentId(), o.paymentType(), o.partyId(), o.debtorAccountId(), creditorKey(o),
                        o.amount().minorUnits(), o.amount().currency().getCurrencyCode(), o.remittance(), o.endToEndId(), o.uetr(),
                        o.status().name(), Date.valueOf(o.businessDate()),
                        o.payeeId(), debtorName, json.writeValueAsString(o.creditor()), o.creditorReference(),
                        o.requestedExecutionDate() == null ? null : Date.valueOf(o.requestedExecutionDate()),
                        o.authorisationRef(), o.authMethod(), o.signedAt() == null ? null : Timestamp.from(o.signedAt()))
                .update();
        } catch (org.springframework.dao.DuplicateKeyException e) {
            if (e.getMessage() != null && (e.getMessage().contains("pay_order_proxy_lookup_once") || e.getMessage().contains("pay_order_xb_lookup_once"))) {
                // two orders raced for one proxy lookup; the unique index let one through (#388): 422, not 500
                throw new com.horus.bap.payments.application.service.ProxyLookupMismatch();
            }
            throw e;
        }
    }

    @Override
    public Optional<PaymentOrderV2> find(String tenantId, String paymentId) {
        return jdbc.sql("SELECT * FROM pay_order WHERE tenant_id = ? AND payment_id = ?").params(tenantId, paymentId)
                .query(this::map).optional();
    }

    @Override
    public List<PaymentOrderV2> findAll(String tenantId, List<String> paymentIds) {
        if (paymentIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT * FROM pay_order WHERE tenant_id = :tenant AND payment_id IN (:ids)").param("tenant", tenantId)
                .param("ids", paymentIds).query(this::map).list();
    }

    @Override
    public Map<String, PayeeName> payeeNames(String tenantId, List<String> paymentIds) {
        Map<String, PayeeName> names = new LinkedHashMap<>();
        if (paymentIds.isEmpty()) {
            return names;
        }
        // The name of a BILLER creditor is copied from the biller list when the order is made, never from the request, so only that copy counts.
        jdbc.sql("""
                SELECT o.payment_id, o.creditor->>'kind' = 'BILLER' AS biller, nullif(btrim(l.qr_merchant_name), '') AS qr_merchant,
                       CASE WHEN o.creditor->>'kind' = 'BILLER' THEN nullif(btrim(o.creditor->>'name'), '')
                            ELSE coalesce(nullif(btrim(o.creditor_display_name), ''), nullif(btrim(l.payee_name_masked), ''),
                                          nullif(btrim(o.creditor->>'name'), ''), nullif(btrim(o.creditor->'beneficiary'->>'name'), '')) END AS payee_name
                  FROM pay_order o
                  LEFT JOIN pay_proxy_lookup l ON l.tenant_id = o.tenant_id AND l.lookup_id = o.creditor->>'proxyLookupId'
                 WHERE o.tenant_id = :tenant AND o.payment_id IN (:ids)""").param("tenant", tenantId).param("ids", paymentIds)
                .query(rs -> {
                    PayeeName p = new PayeeName(rs.getString("payee_name"), rs.getBoolean("biller"), rs.getString("qr_merchant"));
                    if (p.name() != null || p.qrMerchant() != null) {
                        names.put(rs.getString("payment_id"), p);
                    }
                });
        return names;
    }

    @Override
    public boolean proxyLookupUsed(String tenantId, String proxyLookupId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM pay_order WHERE tenant_id = ? AND creditor->>'kind' IN ('PROXY', 'OVERSEAS') "
                        + "AND creditor->>'proxyLookupId' = ?)").params(tenantId, proxyLookupId).query(Boolean.class).single();
    }

    @Override
    public List<PaymentOrderV2> inflightSentBefore(String serviceLevel, Instant cutoff, int limit) {
        return jdbc.sql("SELECT * FROM pay_order WHERE service_level = ? AND status IN ('ROUTED', 'SENT') AND api_version = 2 "
                        + "AND submitted_at < ? ORDER BY submitted_at LIMIT ?")
                .params(serviceLevel, Timestamp.from(cutoff), limit).query(this::map).list();
    }

    @Override
    public Optional<PaymentOrderV2> findForUpdate(String tenantId, String paymentId) {
        return jdbc.sql("SELECT * FROM pay_order WHERE tenant_id = ? AND payment_id = ? FOR UPDATE").params(tenantId, paymentId)
                .query(this::map).optional();
    }

    @Override
    public void update(PaymentOrderV2 o) {
        SubmissionV2 s = o.submission();
        jdbc.sql("UPDATE pay_order SET status = ?, hub_pending = ?, limit_reservation_id = ?, hold_reference = ?, "
                        + "hold_consumed_by_hub = ?, hold_released = ?, submission_state = ?, submission_key = ?, service_level = ?, "
                        + "hub_reference = ?, hub_status = ?, hub_sequence = ?, valid_until = ?, submitted_at = ?, status_at = ?, "
                        + "reason_code = ?, reason_message = ?, iso_reason_code = ?, creditor_display_name = ?, authorisation_ref = ?, "
                        + "auth_method = ?, signed_at = ?, updated_at = ?, authorised_at = ?, settled_at = ?, completed_at = ? "
                        + "WHERE tenant_id = ? AND payment_id = ?")
                .params(o.status().name(), o.hubPending(), o.limitReservationId(), o.holdReference(), o.holdConsumedByHub(),
                        o.holdReleased(), s == null ? null : s.state().name(), s == null ? null : s.key(),
                        s == null ? null : s.serviceLevel(), s == null ? null : s.hubReference(),
                        s == null || s.hubStatus() == null ? null : s.hubStatus().name(), s == null ? null : s.hubSequence(),
                        ts(s == null ? null : s.validUntil()), ts(s == null ? null : s.submittedAt()), ts(s == null ? null : s.statusAt()),
                        o.reasonCode(), o.reasonMessage(), o.isoReasonCode(), o.creditorDisplayName(), o.authorisationRef(),
                        o.authMethod(), ts(o.signedAt()), ts(o.updatedAt()), ts(o.authorisedAt()), ts(o.settledAt()),
                        ts(o.status().isFinal() ? o.updatedAt() : null), o.tenantId(), o.paymentId())
                .update();
        if (o.status().isFinal()) {
            // The sealed bill reference is needed only until the order ends (#310); the masked form and the blind index stay.
            jdbc.sql("UPDATE pay_order SET creditor = creditor - 'billReferenceEnc' WHERE tenant_id = ? AND payment_id = ? "
                    + "AND jsonb_exists(creditor, 'billReferenceEnc')").params(o.tenantId(), o.paymentId()).update();
            // So is the sealed beneficiary of an overseas order; the masked copy and the keyed index stay.
            jdbc.sql("UPDATE pay_order SET creditor = creditor #- '{beneficiary,nameEnc}' #- '{beneficiary,addressEnc}' "
                    + "#- '{beneficiary,accountNumberEnc}' #- '{beneficiary,ibanEnc}' WHERE tenant_id = ? AND payment_id = ? "
                    + "AND creditor ->> 'kind' = 'OVERSEAS' AND jsonb_exists_any(creditor -> 'beneficiary', ARRAY['nameEnc', 'addressEnc', 'accountNumberEnc', 'ibanEnc'])")
                    .params(o.tenantId(), o.paymentId()).update();
        }
    }

    @Override
    public void updateAmount(PaymentOrderV2 o) {
        jdbc.sql("UPDATE pay_order SET amount_minor = ?, authorisation_ref = ?, auth_method = ?, signed_at = ?, updated_at = ? "
                        + "WHERE tenant_id = ? AND payment_id = ?")
                .params(o.amount().minorUnits(), o.authorisationRef(), o.authMethod(), ts(o.signedAt()), ts(o.updatedAt()), o.tenantId(),
                        o.paymentId())
                .update();
    }

    @Override
    public Optional<String> debtorName(String tenantId, String paymentId) {
        return jdbc.sql("SELECT debtor_name FROM pay_order WHERE tenant_id = ? AND payment_id = ?").params(tenantId, paymentId)
                .query(String.class).optional();
    }

    @Override
    public List<PaymentOrderV2> page(String tenantId, String partyId, List<OrderStateV2> states, String afterCursor, int limit) {
        StringBuilder sql = new StringBuilder("SELECT * FROM pay_order WHERE tenant_id = ? AND party_id = ?");
        List<Object> params = new ArrayList<>(List.of(tenantId, partyId));
        if (!states.isEmpty()) {
            sql.append(" AND status IN (").append(String.join(", ", states.stream().map(s -> "?").toList())).append(")");
            states.forEach(s -> params.add(s.name()));
        }
        if (afterCursor != null) {
            String[] parts = afterCursor.split("\\|", 2);
            if (parts.length != 2) {
                throw new IllegalArgumentException("cursor is not one this service issued");
            }
            sql.append(" AND (created_at, payment_id) < (?, ?)");
            params.add(Timestamp.from(Instant.parse(parts[0])));
            params.add(parts[1]);
        }
        sql.append(" ORDER BY created_at DESC, payment_id DESC LIMIT ?");
        params.add(limit + 1);
        return jdbc.sql(sql.toString()).params(params).query(this::map).list();
    }

    @Override
    public List<PaymentOrderV2> pageScheduledOneOffs(String tenantId, String partyId, String afterCursor, int limit) {
        StringBuilder sql = new StringBuilder("SELECT * FROM pay_order o WHERE o.tenant_id = ? AND o.party_id = ? AND o.status = 'SCHEDULED' "
                + "AND o.api_version = 2 AND NOT EXISTS (SELECT 1 FROM pay_standing_instruction_order l "
                + "WHERE l.tenant_id = o.tenant_id AND l.payment_id = o.payment_id)");
        List<Object> params = new ArrayList<>(List.of(tenantId, partyId));
        if (afterCursor != null) {
            String[] parts = afterCursor.split("\\|", 2);
            if (parts.length != 2) {
                throw new IllegalArgumentException("cursor is not one this service issued");
            }
            sql.append(" AND (o.requested_execution_date, o.payment_id) > (?, ?)");
            params.add(Date.valueOf(java.time.LocalDate.parse(parts[0])));
            params.add(parts[1]);
        }
        sql.append(" ORDER BY o.requested_execution_date, o.payment_id LIMIT ?");
        params.add(limit + 1);
        return jdbc.sql(sql.toString()).params(params).query(this::map).list();
    }

    @Override
    public Money liveTotal(String tenantId, String partyId, String paymentType, LocalDate businessDate, String currency) {
        long minor = jdbc.sql("SELECT COALESCE(SUM(amount_minor), 0) FROM pay_order WHERE tenant_id = ? AND party_id = ? "
                        + "AND payment_type = ? AND business_date = ? AND currency = ? AND status NOT IN " + NOT_COUNTED)
                .params(tenantId, partyId, paymentType, Date.valueOf(businessDate), currency).query(Long.class).single();
        return Money.ofMinor(currency, minor);
    }

    @Override
    public List<PaymentOrderV2> claimHoldsToRelease(int limit, Instant now, Instant leaseUntil) {
        return jdbc.sql("""
                UPDATE pay_order o SET hold_release_until = ?
                  FROM (SELECT tenant_id, payment_id FROM pay_order
                         WHERE hold_reference IS NOT NULL AND hold_released = false AND api_version = 2
                           AND (status IN ('FAILED', 'REJECTED', 'EXPIRED', 'BLOCKED')
                                OR (hold_consumed_by_hub = false AND hub_status IN ('ACCP', 'ACSP', 'ACSC')))
                           AND (hold_release_until IS NULL OR hold_release_until < ?)
                         ORDER BY updated_at LIMIT ?
                         FOR UPDATE SKIP LOCKED) c
                 WHERE o.tenant_id = c.tenant_id AND o.payment_id = c.payment_id
                RETURNING o.*""")
                .params(Timestamp.from(leaseUntil), Timestamp.from(now), limit).query(this::map).list();
    }

    @Override
    public List<PaymentOrderV2> claimScheduledDue(java.time.LocalDate today, int limit) {
        return jdbc.sql("SELECT * FROM pay_order WHERE status = 'SCHEDULED' AND api_version = 2 AND requested_execution_date <= ? "
                        + "ORDER BY requested_execution_date, payment_id LIMIT ? FOR UPDATE SKIP LOCKED")
                .params(Date.valueOf(today), limit).query(this::map).list();
    }

    @Override
    public void auditStepUpSpentUnsigned(String tenantId, String auditId, String paymentId, String partyId, String authorisationRef,
                                         String cause, Instant at) {
        jdbc.sql("INSERT INTO pay_control_audit (tenant_id, audit_id, control_kind, subject_id, party_id, action, actor, reason, occurred_at) "
                        + "VALUES (?, ?, 'STEP_UP_SPENT_UNSIGNED', ?, ?, 'step-up spent, order not signed', 'payments-svc', ?, ?)")
                .params(tenantId, auditId, paymentId, partyId, "authorisationRef=" + authorisationRef + "; " + cause, Timestamp.from(at))
                .update();
    }

    @Override
    public boolean firstUseOfStepUp(String tenantId, String authorisationRef, String paymentId, Instant usedAt) {
        return jdbc.sql("INSERT INTO pay_step_up_use (tenant_id, authorisation_ref, payment_id, used_at) VALUES (?, ?, ?, ?) "
                        + "ON CONFLICT (tenant_id, authorisation_ref) DO NOTHING")
                .params(tenantId, authorisationRef, paymentId, Timestamp.from(usedAt)).update() == 1;
    }

    @Override
    public boolean firstSeenHubEvent(String tenantId, String eventId, String eventType, String paymentId) {
        return jdbc.sql("INSERT INTO pay_hub_inbox (tenant_id, event_id, event_type, payment_id) VALUES (?, ?, ?, ?) "
                        + "ON CONFLICT DO NOTHING")
                .params(tenantId, eventId, eventType, paymentId).update() == 1;
    }

    private PaymentOrderV2 map(ResultSet rs, int n) throws SQLException {
        boolean v2 = rs.getInt("api_version") == 2;
        String creditorJson = rs.getString("creditor");
        Map<String, Object> creditor;
        if (creditorJson != null) {
            creditor = json.readValue(creditorJson, MAP);
        } else {
            creditor = new LinkedHashMap<>();
            creditor.put("kind", "ACCOUNT");
            creditor.put("accountNumber", rs.getString("creditor_account_id"));
        }
        String submissionState = rs.getString("submission_state");
        SubmissionV2 submission = submissionState == null ? null : new SubmissionV2(SubmissionV2.State.valueOf(submissionState),
                rs.getString("submission_key"), rs.getString("service_level"), rs.getString("hub_reference"),
                rs.getString("hub_status") == null ? null : HubStatus.valueOf(rs.getString("hub_status")),
                (Long) rs.getObject("hub_sequence"), instant(rs, "valid_until"), instant(rs, "submitted_at"), instant(rs, "status_at"));
        Date red = rs.getDate("requested_execution_date");
        Instant created = instant(rs, "created_at");
        Instant updated = instant(rs, "updated_at");
        Instant completed = instant(rs, "completed_at");
        OrderStateV2 state = OrderStateV2.fromStored(rs.getString("status"));
        return new PaymentOrderV2(rs.getString("tenant_id"), rs.getString("payment_id"), rs.getString("payment_type"),
                rs.getString("party_id"), rs.getString("payee_id"), rs.getString("debtor_account_id"),
                Money.ofMinor(rs.getString("currency").trim(), rs.getLong("amount_minor")), creditor, rs.getString("remittance_info"),
                rs.getString("creditor_reference"), rs.getString("uetr"), rs.getString("end_to_end_id"),
                red == null ? null : red.toLocalDate(), rs.getDate("business_date").toLocalDate(), state, rs.getBoolean("hub_pending"),
                rs.getString("limit_reservation_id"), rs.getString("hold_reference"), (Boolean) rs.getObject("hold_consumed_by_hub"),
                rs.getBoolean("hold_released"), submission, rs.getString("reason_code"), rs.getString("reason_message"),
                rs.getString("iso_reason_code"), rs.getString("creditor_display_name"), rs.getString("authorisation_ref"),
                rs.getString("auth_method"), instant(rs, "signed_at"), created, updated != null ? updated : completed != null ? completed : created,
                instant(rs, "authorised_at"), v2 ? instant(rs, "settled_at") : state == OrderStateV2.SETTLED ? completed : null);
    }

    private static String creditorKey(PaymentOrderV2 o) {
        String kind = o.creditorKind();
        for (String field : List.of("accountNumber", "value", "billReferenceKey", "iban", "accountId")) {
            String v = o.creditorField(field);
            if (v != null) {
                return "ACCOUNT".equals(kind) ? v : kind + ":" + v;
            }
        }
        return kind;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    private static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }
}
