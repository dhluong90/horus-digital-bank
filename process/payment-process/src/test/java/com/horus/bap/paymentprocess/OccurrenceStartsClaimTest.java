package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.paymentprocess.adapter.out.persistence.JdbcOccurrenceStarts;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(properties = {
        "payment-process.downstream.payments-url=http://unused",
       
        "horus.bpm.processes.jobs.poll-interval=5000ms"})
@ActiveProfiles("dev")
class OccurrenceStartsClaimTest {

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

    @Autowired org.springframework.jdbc.core.simple.JdbcClient jdbc;

    /** #312: Satish's rent plan, occurrence 3. A claim whose start died is taken over once, and never while a payment exists. */
    @Test
    void aStaleClaimWithNoPaymentIsTakenOverOnceAndAStartedOneNever() {
        Duration lease = Duration.ofMinutes(2);
        Instant t0 = Instant.parse("2027-02-01T02:00:00Z");
        var first = new JdbcOccurrenceStarts(jdbc, Clock.fixed(t0, ZoneOffset.UTC));
        assertThat(first.claim("bank-a", "sti_A", "C-1001", 3, lease)).isTrue();
        assertThat(first.claim("bank-a", "sti_A", "C-1001", 3, lease)).isFalse();

        var later = new JdbcOccurrenceStarts(jdbc, Clock.fixed(t0.plus(Duration.ofMinutes(3)), ZoneOffset.UTC));
        assertThat(later.stale(lease, 10)).extracting(c -> c.instructionId() + "/" + c.occurrence() + "/" + c.partyId())
                .contains("sti_A/3/C-1001");
        assertThat(later.claim("bank-a", "sti_A", "C-1001", 3, lease)).isTrue();
        assertThat(later.claim("bank-a", "sti_A", "C-1001", 3, lease)).isFalse(); // the takeover is itself a fresh lease

        later.started("bank-a", "sti_A", 3, "pmt_X");
        var muchLater = new JdbcOccurrenceStarts(jdbc, Clock.fixed(t0.plus(Duration.ofDays(1)), ZoneOffset.UTC));
        assertThat(muchLater.claim("bank-a", "sti_A", "C-1001", 3, lease)).isFalse();
        assertThat(muchLater.stale(lease, 10)).noneMatch(c -> c.instructionId().equals("sti_A"));
        assertThat(muchLater.claim("bank-b", "sti_A", "C-1001", 3, lease)).isTrue(); // another tenant's plan with the same id is its own
    }
}
