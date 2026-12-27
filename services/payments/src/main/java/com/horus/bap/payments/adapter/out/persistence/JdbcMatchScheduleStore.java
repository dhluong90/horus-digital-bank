package com.horus.bap.payments.adapter.out.persistence;

import com.horus.bap.payments.application.port.out.MatchScheduleStore;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/** {@code pay_match_schedule} and {@code pay_match_timer} (V60). A claim takes the row with a lease inside one statement. */
public class JdbcMatchScheduleStore implements MatchScheduleStore, MatchScheduleStore.Tenants {

    private final JdbcClient jdbc;

    public JdbcMatchScheduleStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static Timestamp ts(Instant i) {
        return Timestamp.from(i);
    }

    @Override
    public Instant firstSeen(String tenantId, Instant now) {
        jdbc.sql("INSERT INTO pay_match_timer (tenant_id, first_seen) VALUES (:t, :n) ON CONFLICT (tenant_id) DO NOTHING")
                .param("t", tenantId).param("n", ts(now)).update();
        return jdbc.sql("SELECT first_seen FROM pay_match_timer WHERE tenant_id = :t").param("t", tenantId)
                .query((rs, n) -> rs.getTimestamp(1).toInstant()).single();
    }

    @Override
    public boolean ensure(String tenantId, LocalDate day, Instant dueAt, Instant now) {
        return jdbc.sql("""
                INSERT INTO pay_match_schedule (tenant_id, business_date, due_at, state, next_attempt_at, updated_at)
                VALUES (:t, :d, :due, 'PENDING', :due, :n) ON CONFLICT (tenant_id, business_date) DO NOTHING""")
                .param("t", tenantId).param("d", day).param("due", ts(dueAt)).param("n", ts(now)).update() == 1;
    }

    @Override
    public void markDone(String tenantId, LocalDate day, String runId, Instant now) {
        jdbc.sql("""
                UPDATE pay_match_schedule SET state = 'DONE', run_id = :r, lease_until = NULL, updated_at = :n
                WHERE tenant_id = :t AND business_date = :d AND state = 'PENDING'""")
                .param("r", runId).param("n", ts(now)).param("t", tenantId).param("d", day).update();
    }

    @Override
    public Optional<Due> claim(String tenantId, Instant now, Duration lease) {
        return jdbc.sql("""
                UPDATE pay_match_schedule s SET lease_until = :until, attempts = s.attempts + 1, updated_at = :n
                WHERE (s.tenant_id, s.business_date) = (
                    SELECT tenant_id, business_date FROM pay_match_schedule
                    WHERE tenant_id = :t AND state = 'PENDING' AND next_attempt_at <= :n AND (lease_until IS NULL OR lease_until <= :n)
                    ORDER BY business_date LIMIT 1 FOR UPDATE SKIP LOCKED)
                RETURNING s.tenant_id, s.business_date, s.due_at, s.attempts""")
                .param("until", ts(now.plus(lease))).param("n", ts(now)).param("t", tenantId)
                .query((rs, i) -> new Due(rs.getString(1), rs.getObject(2, LocalDate.class), rs.getTimestamp(3).toInstant(), rs.getInt(4)))
                .optional();
    }

    @Override
    public void succeeded(String tenantId, LocalDate day, String runId, Instant now) {
        markDone(tenantId, day, runId, now);
    }

    @Override
    public void retryLater(String tenantId, LocalDate day, String reason, Instant nextAttemptAt, Instant now) {
        jdbc.sql("""
                UPDATE pay_match_schedule SET next_attempt_at = :next, lease_until = NULL, last_reason = :r, updated_at = :n
                WHERE tenant_id = :t AND business_date = :d AND state = 'PENDING'""")
                .param("next", ts(nextAttemptAt)).param("r", reason).param("n", ts(now)).param("t", tenantId).param("d", day).update();
    }

    @Override
    public void giveUp(String tenantId, LocalDate day, String reason, Instant now) {
        jdbc.sql("""
                UPDATE pay_match_schedule SET state = 'GAVE_UP', lease_until = NULL, last_reason = :r, updated_at = :n
                WHERE tenant_id = :t AND business_date = :d AND state = 'PENDING'""")
                .param("r", reason).param("n", ts(now)).param("t", tenantId).param("d", day).update();
    }

    @Override
    public List<Missed> missed(String tenantId, int limit) {
        return jdbc.sql("""
                SELECT s.tenant_id, s.business_date, s.due_at, s.attempts, s.last_reason, s.updated_at FROM pay_match_schedule s
                WHERE s.tenant_id = :t AND s.state = 'GAVE_UP'
                  AND NOT EXISTS (SELECT 1 FROM pay_match_run r WHERE r.tenant_id = s.tenant_id AND r.business_date = s.business_date)
                ORDER BY s.business_date DESC LIMIT :l""")
                .param("t", tenantId).param("l", limit)
                .query((rs, i) -> new Missed(rs.getString(1), rs.getObject(2, LocalDate.class), rs.getTimestamp(3).toInstant(), rs.getInt(4),
                        rs.getString(5), rs.getTimestamp(6).toInstant())).list();
    }

    /** The tenants that have orders: the same source the other background jobs read their tenant from, the stored rows. */
    @Override
    public List<String> tenants() {
        return jdbc.sql("SELECT DISTINCT tenant_id FROM pay_order ORDER BY tenant_id").query(String.class).list();
    }
}
