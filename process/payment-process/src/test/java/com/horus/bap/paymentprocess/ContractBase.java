package com.horus.bap.paymentprocess;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import io.restassured.module.mockmvc.RestAssuredMockMvc;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Base of the generated producer tests for the edge payments-bff to payment-process (D-052). The real service runs with the
 * real engines on a real PostgreSQL, payments and ledger stood in by {@link FakeDownstreams}, and calls carry the token
 * of Satish Kumar (C-1001) as the BFF forwards it.
 */
@SpringBootTest(properties = {"payment-process.downstream.payments-url=http://unused", "payment-process.downstream.ledger-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=100ms"})
@ActiveProfiles("dev")
public abstract class ContractBase {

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
    static class Fakes {
        @Bean
        @Primary
        FakeDownstreams fakeDownstreams() {
            return new FakeDownstreams();
        }

        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("contract tests use the jwt() post processor");
            };
        }
    }

    @Autowired WebApplicationContext context;
    @Autowired FakeDownstreams downstream;
    @Autowired JdbcClient jdbc;

    @BeforeEach
    void givenState() {
        downstream.reset();
        var satish = jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1001")).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payment.start"), new SimpleGrantedAuthority("SCOPE_svc:payment.read"),
                new SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL"));
        RestAssuredMockMvc.mockMvc(MockMvcBuilders.webAppContextSetup(context).apply(springSecurity())
                .defaultRequest(post("/").with(satish)).build());

        jdbc.sql("DELETE FROM prc_idempotency").update();
        jdbc.sql("DELETE FROM prc_payment_case WHERE payment_id IN ('pmt_01JD00000000000000000000C1', 'pmt_01JD00000000000000000000C2')").update();
        // status_completed: S$200.00 Everyday to Savings, done.
        finished("pmt_01JD00000000000000000000C1", 20000, "COMPLETED", null, null, "2026-11-26T09:00:00Z", "2026-11-26T09:00:01Z");
        // status_rejected_over_limit: S$3,500.00, stopped by the daily limit rule.
        finished("pmt_01JD00000000000000000000C2", 350000, "REJECTED", "LIMIT_EXCEEDED",
                "This payment would take your transfers for the day above the daily limit.", "2026-11-26T09:05:00Z", "2026-11-26T09:05:01Z");
        // The limit stood at S$3,000 with S$1,200 used before the S$3,500 payment; the day resets at the next Singapore midnight.
        jdbc.sql("UPDATE prc_payment_case SET limit_rule_set = 'pay-limits', limit_rule_version = 1, limit_outcome = 'DECLINE', "
                + "limit_rule_id = 'LIM-INT-DAILY', limit_daily_minor = 300000, limit_used_minor = 120000, "
                + "limit_resets_at = ? WHERE payment_id = 'pmt_01JD00000000000000000000C2'")
                .param(java.sql.Timestamp.from(Instant.parse("2026-11-26T16:00:00Z"))).update();
    }

    private void finished(String id, long minor, String status, String code, String message, String created, String completed) {
        jdbc.sql("INSERT INTO prc_payment_case (tenant_id, payment_id, customer_id, payment_type, debtor_account_id, creditor_account_id, "
                        + "amount_minor, currency, remittance_info, uetr, status, reason_code, reason_message, created_at, completed_at) "
                        + "VALUES ('bank-a', ?, 'C-1001', 'INTERNAL_TRANSFER', ?, ?, ?, 'SGD', ?, ?, ?, ?, ?, ?, ?)")
                .params(id, FakeDownstreams.EVERYDAY, FakeDownstreams.SAVINGS, minor, "COMPLETED".equals(status) ? "Top up savings" : null,
                        "0b2f6d0a-0000-4000-8000-" + id.substring(id.length() - 12).toLowerCase(), status, code, message,
                        java.sql.Timestamp.from(Instant.parse(created)), java.sql.Timestamp.from(Instant.parse(completed)))
                .update();
    }
}
