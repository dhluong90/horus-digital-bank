package com.horus.bap.paymenthubacl.adapter.out.persistence;

import com.horus.bap.paymenthubacl.application.port.out.MessageLog;
import com.horus.bap.paymenthubacl.domain.model.HubStatus;
import com.horus.bap.paymenthubacl.domain.model.ServiceLevel;
import com.horus.bap.paymenthubacl.domain.model.Submission;
import com.horus.bap.paymenthubacl.domain.model.SubmissionState;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The message log in PostgreSQL ({@code pha_submission}, {@code pha_message_log}, {@code pha_inbox}). */
public final class JdbcMessageLog implements MessageLog {

    private static final String COLUMNS = "tenant_id, payment_id, end_to_end_id, uetr, service_level, valid_until, request_hash, "
            + "state, hub_reference, last_status, correlation_id";

    private final JdbcClient jdbc;

    public JdbcMessageLog(JdbcClient jdbc) {
        this.jdbc = jdbc;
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
    public boolean insert(Submission s) {
        return jdbc.sql("INSERT INTO pha_submission (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING")
                .params(s.tenantId(), s.paymentId(), s.endToEndId(), s.uetr(), s.serviceLevel().name(), Timestamp.from(s.validUntil()),
                        s.requestHash(), s.state().name(), s.hubReference(), s.lastStatus() == null ? null : s.lastStatus().name(),
                        s.correlationId())
                .update() == 1;
    }

    @Override
    public void updateState(String tenantId, String paymentId, SubmissionState state, String hubReference) {
        jdbc.sql("UPDATE pha_submission SET state = ?, hub_reference = coalesce(?, hub_reference), updated_at = now() "
                        + "WHERE tenant_id = ? AND payment_id = ?")
                .params(state.name(), hubReference, tenantId, paymentId).update();
    }

    @Override
    public void recordLastStatus(String tenantId, String paymentId, HubStatus status) {
        jdbc.sql("UPDATE pha_submission SET last_status = ?, updated_at = now() WHERE tenant_id = ? AND payment_id = ?")
                .params(status.name(), tenantId, paymentId).update();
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

    /** A system job across tenants: each row carries its tenant, and every later call is made for that tenant. */
    @Override
    public List<Submission> open(int limit) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM pha_submission WHERE state IN ('ACKNOWLEDGED', 'UNCONFIRMED') "
                        + "AND (last_status IS NULL OR last_status NOT IN ('ACSC', 'RJCT', 'RETURNED')) ORDER BY created_at LIMIT ?")
                .params(limit).query(JdbcMessageLog::row).list();
    }

    private static Submission row(ResultSet rs, int n) throws SQLException {
        String last = rs.getString("last_status");
        return new Submission(rs.getString("tenant_id"), rs.getString("payment_id"), rs.getString("end_to_end_id"), rs.getString("uetr"),
                ServiceLevel.valueOf(rs.getString("service_level")), rs.getTimestamp("valid_until").toInstant(),
                rs.getString("request_hash"), SubmissionState.valueOf(rs.getString("state")), rs.getString("hub_reference"),
                last == null ? null : HubStatus.valueOf(last), rs.getString("correlation_id"));
    }
}
