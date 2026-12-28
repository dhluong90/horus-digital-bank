package com.horus.bap.paymentprocess.adapter.out.persistence;

import com.horus.bap.paymentprocess.application.port.out.OccurrenceStarts;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcOccurrenceStarts implements OccurrenceStarts {

    private final JdbcClient jdbc;
    private final Clock clock;

    public JdbcOccurrenceStarts(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** One statement: a new row, or a stale row with no payment taken over. The conflict row is locked, so two takers cannot both win. */
    @Override
    public boolean claim(String tenantId, String instructionId, String partyId, int occurrence, Duration lease) {
        Timestamp now = Timestamp.from(clock.instant());
        return jdbc.sql("INSERT INTO prc_occurrence_start (tenant_id, instruction_id, occurrence, party_id, claimed_at)"
                        + " VALUES (:t, :i, :o, :p, :now)"
                        + " ON CONFLICT (tenant_id, instruction_id, occurrence) DO UPDATE SET claimed_at = :now, party_id = :p"
                        + " WHERE prc_occurrence_start.payment_id IS NULL AND prc_occurrence_start.claimed_at < :stale")
                .param("t", tenantId).param("i", instructionId).param("o", occurrence).param("p", partyId).param("now", now)
                .param("stale", Timestamp.from(clock.instant().minus(lease)))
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

    @Override
    public Map<String, Integer> unstarted() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        jdbc.sql("SELECT tenant_id, count(*) AS n FROM prc_occurrence_start"
                        + " WHERE payment_id IS NULL AND party_id IS NOT NULL GROUP BY tenant_id ORDER BY tenant_id")
                .query(rs -> {
                    counts.put(rs.getString("tenant_id"), rs.getInt("n"));
                });
        return counts;
    }

    @Override
    public List<Claim> stale(Duration lease, int limit) {
        return jdbc.sql("SELECT tenant_id, instruction_id, party_id, occurrence FROM prc_occurrence_start"
                        + " WHERE payment_id IS NULL AND party_id IS NOT NULL AND claimed_at < :stale ORDER BY claimed_at LIMIT :n")
                .param("stale", Timestamp.from(clock.instant().minus(lease))).param("n", limit)
                .query((rs, n) -> new Claim(rs.getString("tenant_id"), rs.getString("instruction_id"), rs.getString("party_id"),
                        rs.getInt("occurrence")))
                .list();
    }
}
