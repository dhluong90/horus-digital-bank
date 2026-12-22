package com.horus.bap.paymentprocess.adapter.out.persistence;

import com.horus.bap.paymentprocess.application.port.out.RuleDecisionOutbox;
import com.horus.bap.paymentprocess.domain.model.RuleDecisionRecord;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The rule decision queue in {@code prc_rule_decision_outbox} (V17). Every statement carries the tenant. */
public class JdbcRuleDecisionOutbox implements RuleDecisionOutbox {

    private static final int ERROR_MAX = 500;

    private final JdbcClient jdbc;

    public JdbcRuleDecisionOutbox(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean enqueue(RuleDecisionRecord d, Instant now) {
        return jdbc.sql("""
                INSERT INTO prc_rule_decision_outbox (tenant_id, decision_key, payment_id, stage, rule_set, rule_set_version, rule_id, outcome,
                                                      summary, published_at, decided_at, next_attempt_at, created_at)
                VALUES (:t, :k, :p, :stage, :rs, :v, :rid, :o, :s, :pub, :dec, :now, :now)
                ON CONFLICT (tenant_id, payment_id, decision_key) DO NOTHING""")
                .param("t", d.tenantId()).param("k", d.decisionKey()).param("p", d.paymentId()).param("stage", d.stage())
                .param("rs", d.ruleSet()).param("v", d.ruleSetVersion()).param("rid", d.ruleId()).param("o", d.outcome())
                .param("s", d.summary()).param("pub", ts(d.publishedAt())).param("dec", ts(d.decidedAt())).param("now", ts(now))
                .update() == 1;
    }

    @Override
    public List<Due> claimDue(int limit, Duration lease, Instant now) {
        return jdbc.sql("""
                UPDATE prc_rule_decision_outbox o SET next_attempt_at = :until
                WHERE (o.tenant_id, o.payment_id, o.decision_key) IN (
                    SELECT tenant_id, payment_id, decision_key FROM prc_rule_decision_outbox
                    WHERE status = 'PENDING' AND next_attempt_at <= :now
                    ORDER BY next_attempt_at, created_at LIMIT :n FOR UPDATE SKIP LOCKED)
                RETURNING o.*""")
                .param("until", ts(now.plus(lease))).param("now", ts(now)).param("n", limit)
                .query((rs, i) -> new Due(record(rs), rs.getInt("attempts"))).list();
    }

    @Override
    public void markSent(RuleDecisionRecord d, Instant now) {
        jdbc.sql("UPDATE prc_rule_decision_outbox SET status = 'SENT', sent_at = :now, last_error = NULL " + KEY)
                .param("now", ts(now)).param("t", d.tenantId()).param("p", d.paymentId()).param("k", d.decisionKey()).update();
    }

    @Override
    public void markRetry(RuleDecisionRecord d, int attempts, Instant nextAttemptAt, String error) {
        jdbc.sql("UPDATE prc_rule_decision_outbox SET attempts = :a, next_attempt_at = :next, last_error = :e " + KEY)
                .param("a", attempts).param("next", ts(nextAttemptAt)).param("e", cut(error))
                .param("t", d.tenantId()).param("p", d.paymentId()).param("k", d.decisionKey()).update();
    }

    @Override
    public void markDead(RuleDecisionRecord d, int attempts, String error) {
        jdbc.sql("UPDATE prc_rule_decision_outbox SET status = 'DEAD', attempts = :a, last_error = :e " + KEY)
                .param("a", attempts).param("e", cut(error)).param("t", d.tenantId()).param("p", d.paymentId()).param("k", d.decisionKey())
                .update();
    }

    @Override
    public java.util.Map<String, Integer> deadCounts() {
        java.util.Map<String, Integer> counts = new java.util.TreeMap<>();
        jdbc.sql("SELECT tenant_id, count(*) AS n FROM prc_rule_decision_outbox WHERE status = 'DEAD' GROUP BY tenant_id")
                .query((rs, i) -> counts.put(rs.getString("tenant_id"), rs.getInt("n"))).list();
        return counts;
    }

    private static final String KEY = "WHERE tenant_id = :t AND payment_id = :p AND decision_key = :k";

    private static RuleDecisionRecord record(ResultSet rs) throws SQLException {
        Timestamp pub = rs.getTimestamp("published_at");
        return new RuleDecisionRecord(rs.getString("tenant_id"), rs.getString("payment_id"), rs.getString("decision_key"), rs.getString("stage"),
                rs.getString("rule_set"), rs.getInt("rule_set_version"), rs.getString("rule_id"), rs.getString("outcome"),
                rs.getString("summary"), pub == null ? null : pub.toInstant(), rs.getTimestamp("decided_at").toInstant());
    }

    private static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }

    private static String cut(String s) {
        return s == null || s.length() <= ERROR_MAX ? s : s.substring(0, ERROR_MAX);
    }
}
