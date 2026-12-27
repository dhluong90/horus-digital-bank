package com.horus.bap.payments.adapter.out.persistence;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.port.out.StandingInstructionStore;
import com.horus.bap.payments.domain.model.v2.BusinessCalendar;
import com.horus.bap.payments.domain.model.v2.Recurrence;
import com.horus.bap.payments.domain.model.v2.StandingInstruction;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.ObjectMapper;

/** {@code pay_standing_instruction}, its order links and its append-only audit table (V33). */
public class JdbcStandingInstructionStore implements StandingInstructionStore {

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public JdbcStandingInstructionStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public void insert(StandingInstruction s, String actor) {
        Recurrence r = s.recurrence();
        jdbc.sql("INSERT INTO pay_standing_instruction (tenant_id, instruction_id, party_id, payment_type, debtor_account_id, currency, "
                        + "amount_minor, creditor, remittance_info, creditor_reference, frequency, interval_n, count_limit, end_date, "
                        + "business_day_rule, first_date, status, next_occurrence, next_run, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(s.tenantId(), s.instructionId(), s.partyId(), s.paymentType(), s.debtorAccountId(),
                        s.amount().currency().getCurrencyCode(), s.amount().minorUnits(), json.writeValueAsString(s.creditor()),
                        s.remittance(), s.creditorReference(), r.frequency().name(), r.interval(), r.count(), date(r.endDate()),
                        r.rule().name(), Date.valueOf(s.firstDate()), s.status().name(), s.nextOccurrence(), date(s.nextRun()),
                        Timestamp.from(s.createdAt()), Timestamp.from(s.updatedAt()))
                .update();
        audit(s.tenantId(), s.instructionId(), "CREATED", actor, "first run " + s.firstDate(), s.createdAt());
    }

    @Override
    public Optional<StandingInstruction> find(String tenantId, String instructionId) {
        return jdbc.sql("SELECT * FROM pay_standing_instruction WHERE tenant_id = ? AND instruction_id = ?")
                .params(tenantId, instructionId).query(this::map).optional();
    }

    @Override
    public Optional<StandingInstruction> findForUpdate(String tenantId, String instructionId) {
        return jdbc.sql("SELECT * FROM pay_standing_instruction WHERE tenant_id = ? AND instruction_id = ? FOR UPDATE")
                .params(tenantId, instructionId).query(this::map).optional();
    }

    @Override
    public List<StandingInstruction> listByParty(String tenantId, String partyId, int limit) {
        return jdbc.sql("SELECT * FROM pay_standing_instruction WHERE tenant_id = ? AND party_id = ? "
                        + "ORDER BY created_at DESC, instruction_id DESC LIMIT ?")
                .params(tenantId, partyId, limit).query(this::map).list();
    }

    @Override
    public void update(StandingInstruction s, String action, String actor, String detail, Instant at) {
        jdbc.sql("UPDATE pay_standing_instruction SET status = ?, next_occurrence = ?, next_run = ?, updated_at = ? "
                        + "WHERE tenant_id = ? AND instruction_id = ?")
                .params(s.status().name(), s.nextOccurrence(), date(s.nextRun()), Timestamp.from(s.updatedAt()), s.tenantId(),
                        s.instructionId())
                .update();
        audit(s.tenantId(), s.instructionId(), action, actor, detail, at);
    }

    @Override
    public void updateAmount(StandingInstruction s, String action, String actor, String detail, Instant at) {
        jdbc.sql("UPDATE pay_standing_instruction SET amount_minor = ?, updated_at = ? WHERE tenant_id = ? AND instruction_id = ?")
                .params(s.amount().minorUnits(), Timestamp.from(s.updatedAt()), s.tenantId(), s.instructionId()).update();
        audit(s.tenantId(), s.instructionId(), action, actor, detail, at);
    }

    @Override
    public boolean useStepUp(String tenantId, String authorisationRef, String instructionId, Instant at) {
        return jdbc.sql("INSERT INTO pay_step_up_use (tenant_id, authorisation_ref, payment_id, used_at) VALUES (?, ?, ?, ?) "
                        + "ON CONFLICT DO NOTHING")
                .params(tenantId, authorisationRef, instructionId, Timestamp.from(at)).update() == 1;
    }

    @Override
    public Optional<RaiseApproval> raiseApproval(String tenantId, String instructionId) {
        return jdbc.sql("SELECT authorisation_ref, used_at FROM pay_step_up_use WHERE tenant_id = ? AND payment_id = ? "
                        + "ORDER BY used_at DESC, authorisation_ref LIMIT 1").params(tenantId, instructionId)
                .query((rs, n) -> new RaiseApproval(rs.getString("authorisation_ref"), rs.getTimestamp("used_at").toInstant())).optional();
    }

    @Override
    public List<StandingInstruction> claimDue(LocalDate today, int limit) {
        return jdbc.sql("SELECT * FROM pay_standing_instruction WHERE status = 'ACTIVE' AND next_run <= ? "
                        + "ORDER BY next_run, instruction_id LIMIT ? FOR UPDATE SKIP LOCKED")
                .params(Date.valueOf(today), limit).query(this::map).list();
    }

    @Override
    public boolean linkOrder(String tenantId, String instructionId, int occurrence, String paymentId, Instant at) {
        return jdbc.sql("INSERT INTO pay_standing_instruction_order (tenant_id, instruction_id, occurrence, payment_id, linked_at) "
                        + "VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING")
                .params(tenantId, instructionId, occurrence, paymentId, Timestamp.from(at)).update() == 1;
    }

    @Override
    public Optional<OrderV2UseCase.Schedule> linkOf(String tenantId, String paymentId) {
        return jdbc.sql("SELECT instruction_id, occurrence FROM pay_standing_instruction_order WHERE tenant_id = ? AND payment_id = ?")
                .params(tenantId, paymentId)
                .query((rs, n) -> new OrderV2UseCase.Schedule(null, rs.getString("instruction_id"), rs.getInt("occurrence"))).optional();
    }

    @Override
    public boolean occurrenceAnnounced(String tenantId, String instructionId, int occurrence) {
        return audited(tenantId, instructionId, "OCCURRENCE_DUE", "occurrence " + occurrence);
    }

    @Override
    public boolean audited(String tenantId, String instructionId, String action, String detail) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM pay_standing_instruction_audit WHERE tenant_id = ? AND instruction_id = ? "
                        + "AND action = ? AND detail = ?)").params(tenantId, instructionId, action, detail).query(Boolean.class).single();
    }

    @Override
    public Optional<String> orderOf(String tenantId, String instructionId, int occurrence) {
        return jdbc.sql("SELECT payment_id FROM pay_standing_instruction_order WHERE tenant_id = ? AND instruction_id = ? AND occurrence = ?")
                .params(tenantId, instructionId, occurrence).query(String.class).optional();
    }

    @Override
    public Map<String, String> firstOrders(String tenantId, List<String> instructionIds) {
        Map<String, String> first = new java.util.LinkedHashMap<>();
        if (!instructionIds.isEmpty()) {
            jdbc.sql("SELECT instruction_id, payment_id FROM pay_standing_instruction_order WHERE tenant_id = :tenant AND occurrence = 1 "
                            + "AND instruction_id IN (:ids)").param("tenant", tenantId).param("ids", instructionIds)
                    .query(rs -> {
                        first.put(rs.getString("instruction_id"), rs.getString("payment_id"));
                    });
        }
        return first;
    }

    /** The same test as {@code PaymentOrderV2.waitsForItsDay}, for many plans at once. */
    @Override
    public Map<String, LocalDate> firstWaiting(String tenantId, List<String> instructionIds, java.time.ZoneId businessZone) {
        Map<String, LocalDate> days = new java.util.HashMap<>();
        if (!instructionIds.isEmpty()) {
            jdbc.sql("SELECT l.instruction_id, o.requested_execution_date FROM pay_standing_instruction_order l JOIN pay_order o "
                            + "ON o.tenant_id = l.tenant_id AND o.payment_id = l.payment_id WHERE l.tenant_id = :tenant AND l.occurrence = 1 "
                            + "AND l.instruction_id IN (:ids) AND (o.status = 'SCHEDULED' OR o.status = 'PENDING_AUTH' "
                            + "AND (o.updated_at AT TIME ZONE :zone)::date < o.requested_execution_date)")
                    .param("tenant", tenantId).param("ids", instructionIds).param("zone", businessZone.getId())
                    .query(rs -> {
                        days.put(rs.getString("instruction_id"), local(rs.getDate("requested_execution_date")));
                    });
        }
        return days;
    }

    @Override
    public boolean purgeReference(String tenantId, String instructionId) {
        return jdbc.sql("UPDATE pay_standing_instruction SET creditor = creditor - 'billReferenceEnc' WHERE tenant_id = ? "
                        + "AND instruction_id = ? AND jsonb_exists(creditor, 'billReferenceEnc')")
                .params(tenantId, instructionId).update() == 1;
    }

    @Override
    public boolean purgeReferenceWhenDone(String tenantId, String instructionId) {
        return jdbc.sql("UPDATE pay_standing_instruction p SET creditor = creditor - 'billReferenceEnc' WHERE tenant_id = ? "
                        + "AND instruction_id = ? AND status = 'COMPLETED' AND jsonb_exists(creditor, 'billReferenceEnc') AND NOT EXISTS ("
                        + "SELECT 1 FROM pay_standing_instruction_audit due WHERE due.tenant_id = p.tenant_id "
                        + "AND due.instruction_id = p.instruction_id AND due.action = 'OCCURRENCE_DUE' "
                        + "AND NOT EXISTS (SELECT 1 FROM pay_standing_instruction_order o WHERE o.tenant_id = p.tenant_id "
                        + "AND o.instruction_id = p.instruction_id AND 'occurrence ' || o.occurrence = due.detail) "
                        + "AND NOT EXISTS (SELECT 1 FROM pay_standing_instruction_audit m WHERE m.tenant_id = p.tenant_id "
                        + "AND m.instruction_id = p.instruction_id AND m.action = 'OCCURRENCE_MISSED_REPORTED' "
                        + "AND starts_with(m.detail, due.detail || ': ')))")
                .params(tenantId, instructionId).update() == 1;
    }

    @Override
    public boolean reportedMissed(String tenantId, String instructionId, int occurrence) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM pay_standing_instruction_audit WHERE tenant_id = ? AND instruction_id = ? "
                        + "AND action = 'OCCURRENCE_MISSED_REPORTED' AND starts_with(detail, ?))")
                .params(tenantId, instructionId, "occurrence " + occurrence + ": ").query(Boolean.class).single();
    }

    @Override
    public int purgeReferencesBefore(Instant cutoff) {
        return jdbc.sql("UPDATE pay_standing_instruction SET creditor = creditor - 'billReferenceEnc' WHERE status <> 'ACTIVE' "
                        + "AND updated_at < ? AND jsonb_exists(creditor, 'billReferenceEnc')")
                .params(Timestamp.from(cutoff)).update();
    }

    @Override
    public void audit(String tenantId, String instructionId, String action, String actor, String detail, Instant at) {
        jdbc.sql("INSERT INTO pay_standing_instruction_audit (tenant_id, audit_id, instruction_id, action, actor, detail, at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)")
                .params(tenantId, com.horus.bap.commons.web.Ulid.next(), instructionId, action, actor, detail, Timestamp.from(at))
                .update();
    }

    private StandingInstruction map(ResultSet rs, int n) throws SQLException {
        Recurrence r = new Recurrence(Recurrence.Frequency.valueOf(rs.getString("frequency")), rs.getInt("interval_n"),
                (Integer) rs.getObject("count_limit"), local(rs.getDate("end_date")),
                BusinessCalendar.Rule.valueOf(rs.getString("business_day_rule")));
        Map<String, Object> creditor = json.readValue(rs.getString("creditor"), new tools.jackson.core.type.TypeReference<>() { });
        return new StandingInstruction(rs.getString("tenant_id"), rs.getString("instruction_id"), rs.getString("party_id"),
                rs.getString("payment_type"), rs.getString("debtor_account_id"),
                Money.ofMinor(rs.getString("currency").trim(), rs.getLong("amount_minor")), creditor, rs.getString("remittance_info"),
                rs.getString("creditor_reference"), r, rs.getDate("first_date").toLocalDate(),
                StandingInstruction.Status.valueOf(rs.getString("status")), rs.getInt("next_occurrence"), local(rs.getDate("next_run")),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant());
    }

    private static Date date(LocalDate d) {
        return d == null ? null : Date.valueOf(d);
    }

    private static LocalDate local(Date d) {
        return d == null ? null : d.toLocalDate();
    }
}
