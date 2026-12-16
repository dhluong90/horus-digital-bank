package com.horus.bap.iam.adapter.out.persistence;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.iam.application.port.out.StepUpJournal;
import com.horus.bap.iam.domain.model.StepUpAudit;
import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Appends to the immutable audit table and puts the matching event on the outbox, in the caller's transaction. */
public class JdbcStepUpJournal implements StepUpJournal {

    private final JdbcClient jdbc;
    private final Outbox outbox;

    public JdbcStepUpJournal(JdbcClient jdbc, Outbox outbox) {
        this.jdbc = jdbc;
        this.outbox = outbox;
    }

    @Override
    public void record(StepUpAudit a) {
        jdbc.sql("""
                        INSERT INTO iam_step_up_audit (tenant_id, audit_id, challenge_id, party_id, action, method, outcome, reason,
                                                       actor, correlation_id, occurred_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .params(a.tenantId(), a.auditId(), a.challengeId(), a.partyId(), a.action(), a.method(), a.outcome().name(),
                        a.reason(), a.actor(), a.correlationId(), Timestamp.from(a.occurredAt()))
                .update();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("challengeId", a.challengeId());
        data.put("partyId", a.partyId());
        data.put("action", a.action());
        data.put("method", a.method());
        data.put("outcome", a.outcome().name());
        data.put("reason", a.reason());
        data.put("occurredAt", a.occurredAt().toString());
        outbox.append(a.tenantId(), eventType(a.outcome()), a.challengeId() != null ? a.challengeId() : a.partyId(),
                a.correlationId(), null, data);
    }

    @Override
    public int countSince(String tenantId, String partyId, StepUpAudit.Outcome outcome, java.time.Instant since) {
        return jdbc.sql("SELECT count(*) FROM iam_step_up_audit WHERE tenant_id = ? AND party_id = ? AND outcome = ? AND occurred_at >= ?")
                .params(tenantId, partyId, outcome.name(), Timestamp.from(since)).query(Integer.class).single();
    }

    static String eventType(StepUpAudit.Outcome outcome) {
        return switch (outcome) {
            case ISSUED -> "iam.step-up.issued.v1";
            case VERIFIED -> "iam.step-up.verified.v1";
            case CONSUMED -> "iam.step-up.consumed.v1";
            case VERIFY_FAILED, LOCKED, EXPIRED, CONSUME_REFUSED, CUSTOMER_LOCKED -> "iam.step-up.refused.v1";
        };
    }
}
