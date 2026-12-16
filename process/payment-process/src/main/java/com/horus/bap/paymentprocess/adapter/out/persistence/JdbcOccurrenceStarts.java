package com.horus.bap.paymentprocess.adapter.out.persistence;

import com.horus.bap.paymentprocess.application.port.out.OccurrenceStarts;
import java.sql.Timestamp;
import java.time.Clock;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcOccurrenceStarts implements OccurrenceStarts {

    private final JdbcClient jdbc;
    private final Clock clock;

    public JdbcOccurrenceStarts(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public boolean claim(String tenantId, String instructionId, int occurrence) {
        return jdbc.sql("INSERT INTO prc_occurrence_start (tenant_id, instruction_id, occurrence, claimed_at) VALUES (:t, :i, :o, :now)"
                        + " ON CONFLICT DO NOTHING")
                .param("t", tenantId).param("i", instructionId).param("o", occurrence).param("now", Timestamp.from(clock.instant()))
                .update() == 1;
    }

    @Override
    public void started(String tenantId, String instructionId, int occurrence, String paymentId) {
        jdbc.sql("UPDATE prc_occurrence_start SET payment_id = :p WHERE tenant_id = :t AND instruction_id = :i AND occurrence = :o")
                .param("p", paymentId).param("t", tenantId).param("i", instructionId).param("o", occurrence).update();
    }

    @Override
    public void release(String tenantId, String instructionId, int occurrence) {
        jdbc.sql("DELETE FROM prc_occurrence_start WHERE tenant_id = :t AND instruction_id = :i AND occurrence = :o AND payment_id IS NULL")
                .param("t", tenantId).param("i", instructionId).param("o", occurrence).update();
    }
}
