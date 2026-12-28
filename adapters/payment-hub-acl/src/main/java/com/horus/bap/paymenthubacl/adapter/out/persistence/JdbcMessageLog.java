package com.horus.bap.paymenthubacl.adapter.out.persistence;

import com.horus.bap.paymenthubacl.application.port.out.MessageLog;
import com.horus.bap.paymenthubacl.domain.model.HubStatus;
import com.horus.bap.paymenthubacl.domain.model.ServiceLevel;
import com.horus.bap.paymenthubacl.domain.model.Submission;
import com.horus.bap.paymenthubacl.domain.model.SubmissionState;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The message log in PostgreSQL ({@code pha_submission}, {@code pha_message_log}, {@code pha_inbox}). */
public final class JdbcMessageLog implements MessageLog {

    private static final String COLUMNS = "tenant_id, payment_id, end_to_end_id, uetr, service_level, valid_until, request_hash, "
            + "state, hub_reference, hold_reference, last_status, correlation_id";
    private static final String FINAL = "('ACSC', 'RJCT', 'RETURNED')";
    /** States a submission does not leave because a late acknowledgement or "unconfirmed" arrives. */
    private static final String CLOSED = "('REJECTED', 'REFUSED_VALID_UNTIL', 'NOT_RECEIVED')";

    private final JdbcClient jdbc;
    private final Clock clock;

    public JdbcMessageLog(JdbcClient jdbc) {
        this(jdbc, null);
    }

    /** With a clock, a row's {@code created_at} is the service's time, which a simulator may have moved; without, the database's. */
    public JdbcMessageLog(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public Optional<Submission> findByPaymentId(String tenantId, String paymentId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM pha_submission WHERE tenant_id = ? AND payment_id = ?")
                .params(tenantId, paymentId).query(JdbcMessageLog::row).optional();
    }

    @Override
    public Optional<Submission> findByEndToEndId(String tenantId, String endToEndId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM pha_submission WHERE tenant_id = ? AND end_to_end_id = ?")
                .params(tenantId, endToEndId).query(JdbcMessageLog::row).optional();
    }

    @Override
    public Set<String> knownEndToEndIds(String tenantId, Collection<String> endToEndIds) {
        if (endToEndIds.isEmpty()) {
            return Set.of();
        }
        return new HashSet<>(jdbc.sql("SELECT end_to_end_id FROM pha_submission WHERE tenant_id = ? AND end_to_end_id = ANY (?)")
                .params(tenantId, endToEndIds.toArray(String[]::new)).query(String.class).list());
    }

    @Override
    public List<SentOrder> sentBetween(String tenantId, Instant from, Instant to, ServiceLevel serviceLevel, int limit) {
        return jdbc.sql("SELECT payment_id, end_to_end_id, uetr, service_level, state, created_at FROM pha_submission"
                        + " WHERE tenant_id = ? AND created_at >= ? AND created_at < ? AND (?::text IS NULL OR service_level = ?)"
                        + " AND state IN ('SUBMITTING', 'ACKNOWLEDGED', 'UNCONFIRMED') ORDER BY created_at, payment_id LIMIT ?")
                .params(tenantId, Timestamp.from(from), Timestamp.from(to), serviceLevel == null ? null : serviceLevel.name(),
                        serviceLevel == null ? null : serviceLevel.name(), limit)
                .query((rs, n) -> new SentOrder(rs.getString("payment_id"), rs.getString("end_to_end_id"), rs.getString("uetr"),
                        ServiceLevel.valueOf(rs.getString("service_level")), SubmissionState.valueOf(rs.getString("state")),
                        rs.getTimestamp("created_at").toInstant()))
                .list();
    }

    @Override
    public boolean insert(Submission s) {
        if (clock != null) {
            return jdbc.sql("INSERT INTO pha_submission (" + COLUMNS + ", created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
                            + " ON CONFLICT DO NOTHING")
                    .params(s.tenantId(), s.paymentId(), s.endToEndId(), s.uetr(), s.serviceLevel().name(), Timestamp.from(s.validUntil()),
                            s.requestHash(), s.state().name(), s.hubReference(), s.holdReference(),
                            s.lastStatus() == null ? null : s.lastStatus().name(), s.correlationId(), Timestamp.from(clock.instant()),
                            Timestamp.from(clock.instant()))
                    .update() == 1;
        }
        return jdbc.sql("INSERT INTO pha_submission (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING")
                .params(s.tenantId(), s.paymentId(), s.endToEndId(), s.uetr(), s.serviceLevel().name(), Timestamp.from(s.validUntil()),
                        s.requestHash(), s.state().name(), s.hubReference(), s.holdReference(),
                        s.lastStatus() == null ? null : s.lastStatus().name(), s.correlationId())
                .update() == 1;
    }

    @Override
    public void updateState(String tenantId, String paymentId, SubmissionState state, String hubReference, Instant firstPollAt) {
        boolean open = state == SubmissionState.ACKNOWLEDGED || state == SubmissionState.UNCONFIRMED;
        // A late acknowledgement or "unconfirmed" never sets back a closed state (rejected, refused, not received); a submission
        // still SUBMITTING or UNCONFIRMED does become acknowledged, even when its first hub status was already final.
        jdbc.sql("UPDATE pha_submission SET state = CASE WHEN ? AND state IN " + CLOSED + " THEN state ELSE ? END, "
                        + "hub_reference = coalesce(?, hub_reference), updated_at = now(), "
                        + "next_poll_at = CASE WHEN ? AND state NOT IN " + CLOSED + " AND (last_status IS NULL OR last_status NOT IN " + FINAL + ") "
                        + "THEN coalesce(next_poll_at, ?) END "
                        + "WHERE tenant_id = ? AND payment_id = ?")
                .params(open, state.name(), hubReference, open, firstPollAt == null ? null : Timestamp.from(firstPollAt), tenantId, paymentId)
                .update();
    }

    /** Never overwrites a final status, except that a return follows a settlement (review of #273, S4). */
    @Override
    public void recordLastStatus(String tenantId, String paymentId, HubStatus status) {
        jdbc.sql("UPDATE pha_submission SET last_status = ?, poll_attempts = 0, updated_at = now(), "
                        + "next_poll_at = CASE WHEN ? IN " + FINAL + " THEN NULL ELSE next_poll_at END "
                        + "WHERE tenant_id = ? AND payment_id = ? AND (last_status IS NULL OR last_status NOT IN " + FINAL
                        + " OR (last_status = 'ACSC' AND ? = 'RETURNED'))")
                .params(status.name(), status.name(), tenantId, paymentId, status.name()).update();
    }

    @Override
    public void append(String tenantId, String paymentId, String uetr, String kind, String detail) {
        jdbc.sql("INSERT INTO pha_message_log (tenant_id, payment_id, uetr, kind, detail) VALUES (?, ?, ?, ?, ?)")
                .params(tenantId, paymentId, uetr, kind, detail).update();
    }

    @Override
    public boolean firstSeen(String tenantId, String hubMessageId) {
        return jdbc.sql("INSERT INTO pha_inbox (tenant_id, hub_message_id) VALUES (?, ?) ON CONFLICT DO NOTHING")
                .params(tenantId, hubMessageId).update() == 1;
    }

    /**
     * A system job across tenants: each row carries its tenant, and every later call is made for that tenant. The window
     * ranks each tenant's due orders; ordering by that rank gives every tenant its earliest order before any tenant its
     * second. {@code SKIP LOCKED} leaves rows that another replica is claiming.
     */
    @Override
    public List<DueOrder> claimDue(Instant now, int limit) {
        Timestamp at = Timestamp.from(now);
        return jdbc.sql("WITH due AS (SELECT tenant_id, payment_id, "
                        + "row_number() OVER (PARTITION BY tenant_id ORDER BY next_poll_at, payment_id) AS turn "
                        + "FROM pha_submission WHERE next_poll_at <= ?) "
                        + "SELECT s.tenant_id, s.payment_id, s.end_to_end_id, s.uetr, s.service_level, s.valid_until, s.request_hash, "
                        + "s.state, s.hub_reference, s.hold_reference, s.last_status, s.correlation_id, s.poll_attempts "
                        + "FROM pha_submission s JOIN due d ON d.tenant_id = s.tenant_id AND d.payment_id = s.payment_id "
                        + "WHERE s.next_poll_at <= ? ORDER BY d.turn, s.next_poll_at LIMIT ? FOR UPDATE OF s SKIP LOCKED")
                .params(at, at, limit)
                .query((rs, n) -> new DueOrder(row(rs, n), rs.getInt("poll_attempts"))).list();
    }

    @Override
    public void reschedule(String tenantId, String paymentId, Instant nextPollAt) {
        jdbc.sql("UPDATE pha_submission SET next_poll_at = ?, poll_attempts = poll_attempts + 1 "
                        + "WHERE tenant_id = ? AND payment_id = ? AND next_poll_at IS NOT NULL")
                .params(Timestamp.from(nextPollAt), tenantId, paymentId).update();
    }

    private static Submission row(ResultSet rs, int n) throws SQLException {
        String last = rs.getString("last_status");
        return new Submission(rs.getString("tenant_id"), rs.getString("payment_id"), rs.getString("end_to_end_id"), rs.getString("uetr"),
                ServiceLevel.valueOf(rs.getString("service_level")), rs.getTimestamp("valid_until").toInstant(),
                rs.getString("request_hash"), SubmissionState.valueOf(rs.getString("state")), rs.getString("hub_reference"),
                rs.getString("hold_reference"), last == null ? null : HubStatus.valueOf(last), rs.getString("correlation_id"));
    }
}
