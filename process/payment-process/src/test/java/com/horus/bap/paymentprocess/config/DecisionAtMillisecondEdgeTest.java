package com.horus.bap.paymentprocess.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.paymentprocess.application.port.out.LimitDecisionLookup;
import io.github.dhluong90.bpm.rules.api.DecisionInput;
import io.github.dhluong90.bpm.rules.api.DecisionResult;
import io.github.dhluong90.bpm.rules.api.RuleEngine;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * #291: a payment stopped in an incident at account validation because the decision of {@code pay-account-validation}
 * it had just made was "not found" on every retry. The engine read the system clock in nanoseconds (Linux); an instant
 * in the last half microsecond of a millisecond was rounded up into the next millisecond when stored, while the
 * decision id (a ULID) kept the earlier millisecond, so the lookup by id missed the row. Here every instant the source
 * clock gives lies 300 ns before a millisecond ends; through the host clock, the decision is still found by id.
 */
@SpringBootTest(properties = {"payment-process.downstream.payments-url=http://unused",
        "payment-process.downstream.ledger-url=http://unused"})
@ActiveProfiles("dev")
class DecisionAtMillisecondEdgeTest {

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

    /** The system clock, moved to 999,700 ns into each millisecond: the instants that were rounded into the next one. */
    static final class MillisecondEdgeClock extends Clock {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.now().truncatedTo(ChronoUnit.MILLIS).plusNanos(999_700);
        }
    }

    @TestConfiguration
    static class EdgeClock {
        @Bean
        @Primary
        Clock edgeClock() {
            return PaymentProcessConfig.storablePrecision(new MillisecondEdgeClock());
        }

        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("tests set the security context");
            };
        }
    }

    @Autowired RuleEngine rules;
    @Autowired LimitDecisionLookup decisions;
    @Autowired Clock clock;

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void aDecisionMadeAtTheEndOfAMillisecondIsFoundByItsId() {
        assertThat(clock.instant().getNano() % 1_000).as("host clock ticks in whole microseconds").isZero();
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "none").claim("tenant_id", "bank-a").claim("sub", "payment-process").build();
        // ROLE_PAYMENT_CHANNEL holds rules:evaluate (application.yml), as the payment steps do.
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL"))));

        // Satish (C-1001) moves S$100.00 to his own Savings: the payee rule says no confirmation is needed.
        for (int i = 0; i < 20; i++) {
            DecisionResult made = rules.evaluate("pay-payee-confirmation",
                    DecisionInput.of(Map.of("method", "OWN_ACCOUNT", "nameConfirmed", false)));
            assertThat(decisions.byDecisionId("bank-a", made.decisionId()))
                    .as("decision %s read back by id", made.decisionId())
                    .hasValueSatisfying(d -> assertThat(d.ruleSet()).isEqualTo("pay-payee-confirmation"));
        }
    }
}
