package com.horus.bap.paymentprocess.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.LoggedDecisionLookup;
import com.horus.bap.paymentprocess.application.port.out.RuleDecisionOutbox;
import com.horus.bap.paymentprocess.application.port.out.RuleDecisionSink;
import com.horus.bap.paymentprocess.domain.model.RuleDecisionRecord;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * #329: Satish Kumar's S$250.00 payment has a screening decision (pay-screening v7, rule SCR-CLEAR). The reporter queues it once; the relay posts
 * it after commit, waits longer after each failure and dead-letters it after the configured attempts.
 */
class RuleDecisionRelayTest {

    static final Instant NOW = Instant.parse("2026-12-11T09:00:00Z");

    /** In-memory queue with the same states as the table. */
    static final class MemoryOutbox implements RuleDecisionOutbox {
        record Row(RuleDecisionRecord d, String status, int attempts, Instant next, String error) {
        }

        final Map<String, Row> rows = new LinkedHashMap<>();

        private static String k(RuleDecisionRecord d) {
            return d.tenantId() + "|" + d.paymentId() + "|" + d.decisionKey();
        }

        @Override
        public boolean enqueue(RuleDecisionRecord d, Instant now) {
            return rows.putIfAbsent(k(d), new Row(d, "PENDING", 0, now, null)) == null;
        }

        @Override
        public List<Due> claimDue(int limit, Duration lease, Instant now) {
            List<Due> due = new ArrayList<>();
            for (Map.Entry<String, Row> e : new ArrayList<>(rows.entrySet())) {
                Row r = e.getValue();
                if (due.size() < limit && r.status().equals("PENDING") && !r.next().isAfter(now)) {
                    rows.put(e.getKey(), new Row(r.d(), r.status(), r.attempts(), now.plus(lease), r.error()));
                    due.add(new Due(r.d(), r.attempts()));
                }
            }
            return due;
        }

        @Override
        public void markSent(RuleDecisionRecord d, Instant now) {
            rows.put(k(d), new Row(d, "SENT", rows.get(k(d)).attempts(), now, null));
        }

        @Override
        public void markRetry(RuleDecisionRecord d, int attempts, Instant next, String error) {
            rows.put(k(d), new Row(d, "PENDING", attempts, next, error));
        }

        @Override
        public void markDead(RuleDecisionRecord d, int attempts, String error) {
            rows.put(k(d), new Row(d, "DEAD", attempts, rows.get(k(d)).next(), error));
        }

        @Override
        public Map<String, Integer> deadCounts() {
            Map<String, Integer> counts = new java.util.TreeMap<>();
            rows.values().stream().filter(r -> r.status().equals("DEAD")).forEach(r -> counts.merge(r.d().tenantId(), 1, Integer::sum));
            return counts;
        }
    }

    static final class MutableClock extends Clock {
        Instant now = NOW;

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    final MemoryOutbox outbox = new MemoryOutbox();
    final MutableClock clock = new MutableClock();
    final List<RuleDecisionRecord> posted = new ArrayList<>();
    RuntimeException failure;

    final RuleDecisionSink sink = d -> {
        if (failure != null) {
            throw failure;
        }
        posted.add(d);
    };

    final LoggedDecisionLookup log = (tenant, id) -> id.equals("dec_none") ? Optional.empty()
            : Optional.of(new LoggedDecisionLookup.Logged("pay-screening", 7, "ALLOW", "SCR-CLEAR", NOW.minusSeconds(5), NOW.minus(Duration.ofDays(30))));

    final RuleDecisionReporter reporter = new RuleDecisionReporter(log, outbox, clock);
    final RuleDecisionRelay relay = new RuleDecisionRelay(outbox, sink, clock, Duration.ofMinutes(1), 3, Duration.ofSeconds(5), Duration.ofSeconds(20));

    @Test
    void reportsTheLoggedDecisionOnceWithTheRuleSetVersionAndTheRuleThatMatched() {
        assertThat(reporter.report("bank-a", "pmt_1", "SCREENING", "dec_1")).isTrue();
        assertThat(reporter.report("bank-a", "pmt_1", "SCREENING", "dec_1")).as("the same decision again").isFalse();

        RuleDecisionRecord d = outbox.rows.values().iterator().next().d();
        assertThat(outbox.rows).hasSize(1);
        assertThat(d.decisionKey()).isEqualTo("SCREENING:dec_1");
        assertThat(d.ruleSet()).isEqualTo("pay-screening");
        assertThat(d.ruleSetVersion()).isEqualTo(7);
        assertThat(d.ruleId()).isEqualTo("SCR-CLEAR");
        assertThat(d.outcome()).isEqualTo("ALLOW");
        assertThat(d.decidedAt()).isEqualTo(NOW.minusSeconds(5));
    }

    @Test
    void aDecisionTheLogCannotReturnIsSkippedNotFatal() {
        assertThat(reporter.report("bank-a", "pmt_1", "SCREENING", "dec_none")).isFalse();
        assertThat(reporter.report("bank-a", "pmt_1", "SCREENING", " ")).isFalse();
        assertThat(outbox.rows).isEmpty();
    }

    @Test
    void relaySendsAfterCommitAndMarksTheRowSent() {
        reporter.report("bank-a", "pmt_1", "SCREENING", "dec_1");

        assertThat(relay.relay(10)).isEqualTo(1);

        assertThat(posted).extracting(RuleDecisionRecord::decisionKey).containsExactly("SCREENING:dec_1");
        assertThat(outbox.rows.values()).extracting(MemoryOutbox.Row::status).containsExactly("SENT");
        assertThat(relay.relay(10)).as("nothing left to send").isZero();
    }

    @Test
    void anOutageIsRetriedWithGrowingWaitAndThenDelivered() {
        reporter.report("bank-a", "pmt_1", "LIMITS", "dec_1");
        failure = new DownstreamUnavailableException("payments did not answer", null);

        assertThat(relay.relay(10)).isZero();
        MemoryOutbox.Row first = outbox.rows.values().iterator().next();
        assertThat(first.status()).isEqualTo("PENDING");
        assertThat(first.attempts()).isEqualTo(1);
        assertThat(first.next()).isEqualTo(NOW.plusSeconds(5));

        clock.now = NOW.plusSeconds(4);
        assertThat(relay.relay(10)).as("too early").isZero();
        assertThat(outbox.rows.values().iterator().next().attempts()).isEqualTo(1);

        clock.now = NOW.plusSeconds(5);
        relay.relay(10);
        assertThat(outbox.rows.values().iterator().next().next()).as("second wait doubles").isEqualTo(NOW.plusSeconds(15));

        failure = null;
        clock.now = NOW.plusSeconds(15);
        assertThat(relay.relay(10)).isEqualTo(1);
        assertThat(outbox.rows.values()).extracting(MemoryOutbox.Row::status).containsExactly("SENT");
    }

    @Test
    void afterTheLastAttemptTheDecisionIsDeadLettered() {
        reporter.report("bank-a", "pmt_1", "LIMITS", "dec_1");
        failure = new DownstreamUnavailableException("payments answered 503", null);

        for (int i = 0; i < 3; i++) {
            clock.now = clock.now.plus(Duration.ofMinutes(5));
            relay.relay(10);
        }

        MemoryOutbox.Row row = outbox.rows.values().iterator().next();
        assertThat(row.status()).isEqualTo("DEAD");
        assertThat(row.attempts()).isEqualTo(3);
        assertThat(row.error()).contains("503");
        assertThat(outbox.deadCounts()).containsEntry("bank-a", 1).doesNotContainKey("bank-b");
    }

    @Test
    void aTokenRejectedWithA401IsRetriedAndDeliveredOnceAccepted() throws Exception {
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            ex.getRequestBody().readAllBytes();
            ex.sendResponseHeaders(calls.incrementAndGet() == 1 ? 401 : 200, -1);
            ex.close();
        });
        server.start();
        try {
            var props = new com.horus.bap.paymentprocess.adapter.out.http.DownstreamProperties("http://127.0.0.1:" + server.getAddress().getPort(),
                    "http://unused", "http://unused", null, "services", null, Duration.ofSeconds(2), Duration.ofSeconds(5));
            var real = new com.horus.bap.paymentprocess.adapter.out.http.RestRuleDecisionSink(
                    org.springframework.web.client.RestClient.builder(), props,
                    new com.horus.bap.commons.web.ServiceTokenProvider(null, "services", null, org.springframework.web.client.RestClient.builder(), clock));
            RuleDecisionRelay realRelay = new RuleDecisionRelay(outbox, real, clock, Duration.ofMinutes(1), 3, Duration.ofSeconds(5), Duration.ofSeconds(20));
            reporter.report("bank-a", "pmt_1", "SCREENING", "dec_1");

            assertThat(realRelay.relay(10)).as("401 first").isZero();
            MemoryOutbox.Row waiting = outbox.rows.values().iterator().next();
            assertThat(waiting.status()).isEqualTo("PENDING");
            assertThat(waiting.attempts()).isEqualTo(1);
            assertThat(waiting.error()).contains("401");

            clock.now = NOW.plusSeconds(5);
            assertThat(realRelay.relay(10)).as("then accepted").isEqualTo(1);
            assertThat(outbox.rows.values()).extracting(MemoryOutbox.Row::status).containsExactly("SENT");
            assertThat(calls).hasValue(2);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aDecisionPaymentsRefusesForGoodIsDeadLetteredAtOnce() {
        reporter.report("bank-a", "pmt_1", "LIMITS", "dec_1");
        failure = new RuleDecisionSink.Rejected("payments answered 422");

        relay.relay(10);

        assertThat(outbox.rows.values()).extracting(MemoryOutbox.Row::status).containsExactly("DEAD");
        assertThat(outbox.rows.values().iterator().next().attempts()).isEqualTo(1);
    }

    @Test
    void theWaitDoublesUpToTheCap() {
        assertThat(relay.backoff(1)).isEqualTo(Duration.ofSeconds(5));
        assertThat(relay.backoff(2)).isEqualTo(Duration.ofSeconds(10));
        assertThat(relay.backoff(3)).isEqualTo(Duration.ofSeconds(20));
        assertThat(relay.backoff(9)).isEqualTo(Duration.ofSeconds(20));
    }
}
