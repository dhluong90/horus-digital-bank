package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.paymentprocess.application.port.out.RuleDecisionOutbox;
import com.horus.bap.paymentprocess.domain.model.RuleDecisionRecord;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** #329: the queue of rule decisions in PostgreSQL (V17): one row per decision key, a lease so two relays never send one row, a tenant on every read. */
@SpringBootTest(properties = {"payment-process.downstream.payments-url=http://unused", "horus.bpm.processes.jobs.poll-interval=5000ms",
        "payment-process.rule-decisions.relay-enabled=false"})
@ActiveProfiles("dev")
class JdbcRuleDecisionOutboxTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=payment_process");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @TestConfiguration
    static class StubJwt {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("not used");
            };
        }
    }

    static final Instant NOW = Instant.parse("2026-12-11T09:00:00Z");

    @Autowired RuleDecisionOutbox outbox;
    @Autowired JdbcClient jdbc;

    @BeforeEach
    void clean() {
        jdbc.sql("DELETE FROM prc_rule_decision_outbox").update();
    }

    private static RuleDecisionRecord decision(String tenant, String payment, String key) {
        return new RuleDecisionRecord(tenant, payment, key, "LIMITS", "pay-limits", 4, "LIM-RETAIL-MOBILE", "WITHIN_LIMIT", null,
                NOW.minus(Duration.ofDays(12)), NOW);
    }

    @Test
    void theSameDecisionKeyIsQueuedOnce() {
        assertThat(outbox.enqueue(decision("bank-a", "pmt_1", "LIMITS:d1"), NOW)).isTrue();
        assertThat(outbox.enqueue(decision("bank-a", "pmt_1", "LIMITS:d1"), NOW)).isFalse();
        assertThat(outbox.enqueue(decision("bank-b", "pmt_1", "LIMITS:d1"), NOW)).as("another bank, another row").isTrue();
    }

    @Test
    void aClaimedRowIsLeasedUntilTheLeaseEndsAndKeepsItsVersion() {
        outbox.enqueue(decision("bank-a", "pmt_1", "LIMITS:d1"), NOW);

        var first = outbox.claimDue(10, Duration.ofMinutes(1), NOW);
        assertThat(first).singleElement().satisfies(d -> {
            assertThat(d.decision().ruleSetVersion()).isEqualTo(4);
            assertThat(d.decision().ruleId()).isEqualTo("LIM-RETAIL-MOBILE");
            assertThat(d.decision().publishedAt()).isEqualTo(NOW.minus(Duration.ofDays(12)));
            assertThat(d.attempts()).isZero();
        });
        assertThat(outbox.claimDue(10, Duration.ofMinutes(1), NOW.plusSeconds(30))).as("still leased").isEmpty();
        assertThat(outbox.claimDue(10, Duration.ofMinutes(1), NOW.plusSeconds(61))).as("lease over, a died relay is covered").hasSize(1);
    }

    @Test
    void sentRowsAreNotClaimedAgainAndRetriesWaitAndDeadRowsAreCounted() {
        RuleDecisionRecord sent = decision("bank-a", "pmt_1", "LIMITS:d1");
        RuleDecisionRecord retry = decision("bank-a", "pmt_2", "LIMITS:d2");
        RuleDecisionRecord dead = decision("bank-a", "pmt_3", "LIMITS:d3");
        for (RuleDecisionRecord d : new RuleDecisionRecord[] {sent, retry, dead}) {
            outbox.enqueue(d, NOW);
        }
        outbox.claimDue(10, Duration.ofSeconds(1), NOW);

        outbox.markSent(sent, NOW);
        outbox.markRetry(retry, 1, NOW.plusSeconds(5), "payments answered 503");
        outbox.markDead(dead, 8, "x".repeat(900));

        assertThat(outbox.claimDue(10, Duration.ofMinutes(1), NOW.plusSeconds(2))).isEmpty();
        assertThat(outbox.claimDue(10, Duration.ofMinutes(1), NOW.plusSeconds(6))).singleElement()
                .satisfies(d -> assertThat(d.attempts()).isEqualTo(1));
        assertThat(outbox.deadCount("bank-a")).isEqualTo(1);
        assertThat(outbox.deadCount("bank-b")).isZero();
        assertThat(jdbc.sql("SELECT length(last_error) FROM prc_rule_decision_outbox WHERE decision_key = 'LIMITS:d3'").query(Integer.class)
                .single()).isEqualTo(500);
    }
}
