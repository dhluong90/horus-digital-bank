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
 * real engines on a real PostgreSQL, payments and customer stood in by {@link FakeDownstreams}, and calls carry the token
 * of Satish Kumar (C-1001) as the BFF forwards it.
 */
@SpringBootTest(properties = {"payment-process.downstream.payments-url=http://unused",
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

    /**
     * Stands in for the engine's message delivery on the step-up contracts: the HTTP edge is what these contracts pin; the
     * delivery itself is covered end to end by {@code StepUpWaitFlowTest}. Only the waiting payment's id is delivered.
     */
    @TestConfiguration
    static class Delivery {
        @Bean
        @Primary
        com.horus.bap.paymentprocess.application.port.out.ProcessMessageCorrelator contractCorrelator() {
            return (tenantId, messageName, correlationKey, variables, idempotencyKey) ->
                    (WAITING.equals(correlationKey) && "payment.step-up.token".equals(messageName)
                            || REPEAT.equals(correlationKey) && "payment.duplicate.answer".equals(messageName))
                            ? com.horus.bap.paymentprocess.application.port.out.ProcessMessageCorrelator.CorrelationOutcome.DELIVERED
                            : com.horus.bap.paymentprocess.application.port.out.ProcessMessageCorrelator.CorrelationOutcome.NOT_CORRELATED;
        }
    }

    static final String WAITING = "pmt_01JD00000000000000000000C3";
    static final String REPEAT = "pmt_01JD00000000000000000000C7";
    static final String SENT = "pmt_01JD00000000000000000000C4";
    static final String HELD = "pmt_01JD00000000000000000000C8";
    static final String HELD_OTHER = "pmt_01JD00000000000000000000C9";

    @Autowired WebApplicationContext context;
    @Autowired FakeDownstreams downstream;
    @Autowired JdbcClient jdbc;

    @BeforeEach
    void givenState() {
        downstream.reset();
        // A new token (new jti) for every request: a start token is single use.
        org.springframework.test.web.servlet.request.RequestPostProcessor satish = request -> ExchangedTokens.jwt("bank-a", "C-1001").authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payment.start"), new SimpleGrantedAuthority("SCOPE_svc:payment.step-up"), new SimpleGrantedAuthority("SCOPE_svc:payment.duplicate-answer"), new SimpleGrantedAuthority("SCOPE_svc:payment.read"),
                new SimpleGrantedAuthority("SCOPE_svc:payment.creditor.read"), new SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL")).postProcessRequest(request);
        RestAssuredMockMvc.mockMvc(MockMvcBuilders.webAppContextSetup(context).apply(springSecurity())
                .defaultRequest(post("/").with(satish)).build());

        jdbc.sql("DELETE FROM prc_idempotency").update();
        // request_started / request_in_progress: Satish's start that made the first payment, and one still running.
        jdbc.sql("INSERT INTO prc_idempotency (tenant_id, operation, idem_key, request_hash, status, response_status, response_body) VALUES "
                + "('bank-a', 'startPayment:C-1001', 'k-contract-started', 'h', 'COMPLETED', 202, "
                + "'{\"paymentId\":\"pmt_01JD00000000000000000000C1\",\"status\":\"PENDING\"}'), "
                + "('bank-a', 'startPayment:C-1001', 'k-contract-running', 'h', 'IN_PROGRESS', NULL, NULL)").update();
        jdbc.sql("DELETE FROM prc_duplicate_prompt WHERE payment_id = '" + REPEAT + "'").update();
        jdbc.sql("DELETE FROM prc_callback_hold WHERE payment_id IN ('" + HELD + "', '" + HELD_OTHER + "')").update();
        jdbc.sql("DELETE FROM prc_payment_case WHERE payment_id IN ('" + HELD + "', '" + HELD_OTHER + "')").update();
        jdbc.sql("DELETE FROM prc_payment_case WHERE payment_id IN ('pmt_01JD00000000000000000000C1', 'pmt_01JD00000000000000000000C2', "
                + "'" + WAITING + "', '" + SENT + "', 'pmt_01JD00000000000000000000C5', 'pmt_01JD00000000000000000000C6', '" + REPEAT + "')").update();
        // status_completed: S$200.00 Everyday to Savings, done.
        finished("pmt_01JD00000000000000000000C1", 20000, "COMPLETED", null, null, "2026-11-26T09:00:00Z", "2026-11-26T09:00:01Z");
        // status_rejected_over_limit: S$3,500.00, stopped by the daily limit rule.
        finished("pmt_01JD00000000000000000000C2", 350000, "REJECTED", "LIMIT_EXCEEDED",
                "This payment would take your transfers for the day above the daily limit.", "2026-11-26T09:05:00Z", "2026-11-26T09:05:01Z");
        // send_step_up_token*: S$1,000.00 to DBS waits in PENDING_AUTH for Satish's Face ID; the other was already signed and sent.
        pending(WAITING, "PENDING_AUTH");
        pending(SENT, "ROUTED");
        // creditor_of_other_bank_payment: S$1,000.00 to Lim Mei Ling's account 0123456789 at DBS.
        jdbc.sql("INSERT INTO prc_payment_case (tenant_id, payment_id, customer_id, payment_type, debtor_account_id, creditor_account_id, "
                + "creditor_bank_code, creditor_name, amount_minor, currency, uetr, status, created_at) VALUES ('bank-a', "
                + "'pmt_01JD00000000000000000000C5', 'C-1001', 'SG_FAST_ACCOUNT', ?, '0123456789', 'DBSSSGSG', 'Lim Mei Ling', 100000, "
                + "'SGD', '0b2f6d0a-0000-4000-8000-000000000c05', 'PENDING', now())").param(FakeDownstreams.EVERYDAY).update();
        // status_scanned_qr: S$12.50 paid from a scanned SGQR of Rohan's shop (a lookup and an opaque QR reference, no account).
        jdbc.sql("INSERT INTO prc_payment_case (tenant_id, payment_id, customer_id, payment_type, debtor_account_id, proxy_lookup_id, qr_ref, "
                + "amount_minor, currency, uetr, status, created_at, completed_at) VALUES ('bank-a', 'pmt_01JD00000000000000000000C6', 'C-1001', "
                + "'SG_P2P', ?, 'pxl_01JD00000000000000000000L1', 'qr_01JD00000000000000000000Q1', 1250, 'SGD', "
                + "'0b2f6d0a-0000-4000-8000-000000000c06', 'COMPLETED', now(), now())").param(FakeDownstreams.EVERYDAY).update();
        // status_duplicate_waiting, send_duplicate_answer: S$200.00 to Ben Lim again, four minutes after the first. It waits for Satish's answer.
        jdbc.sql("INSERT INTO prc_payment_case (tenant_id, payment_id, customer_id, payment_type, debtor_account_id, creditor_account_id, "
                + "amount_minor, currency, uetr, status, created_at) VALUES ('bank-a', '" + REPEAT + "', 'C-1001', 'INTERNAL_TRANSFER', ?, ?, "
                + "20000, 'SGD', '0b2f6d0a-0000-4000-8000-000000000c07', 'PENDING', now())").param(FakeDownstreams.EVERYDAY).param(FakeDownstreams.SAVINGS).update();
        jdbc.sql("INSERT INTO prc_duplicate_prompt (tenant_id, payment_id, earlier_payment_id, payee_name_masked, amount_minor, currency, "
                + "earlier_created_at, state, created_at) VALUES ('bank-a', '" + REPEAT + "', 'pmt_01JD00000000000000000000C1', 'Ben L***', 20000, "
                + "'SGD', ?, 'WAITING', now())").param(java.sql.Timestamp.from(Instant.parse("2026-12-14T09:56:00Z"))).update();
        // held_payments: S$1,000.00 held for a call-back; another customer's held payment must never be listed.
        jdbc.sql("INSERT INTO prc_payment_case (tenant_id, payment_id, customer_id, payment_type, debtor_account_id, creditor_account_id, "
                + "amount_minor, currency, uetr, status, created_at) VALUES ('bank-a', '" + HELD + "', 'C-1001', 'INTERNAL_TRANSFER', ?, ?, "
                + "100000, 'SGD', '0b2f6d0a-0000-4000-8000-000000000c08', 'PENDING', ?)").param(FakeDownstreams.EVERYDAY)
                .param(FakeDownstreams.SAVINGS).param(java.sql.Timestamp.from(Instant.parse("2026-12-15T12:42:00Z"))).update();
        jdbc.sql("INSERT INTO prc_payment_case (tenant_id, payment_id, customer_id, payment_type, debtor_account_id, creditor_account_id, "
                + "amount_minor, currency, uetr, status, created_at) VALUES ('bank-a', '" + HELD_OTHER + "', 'C-2002', 'INTERNAL_TRANSFER', ?, ?, "
                + "500000, 'SGD', '0b2f6d0a-0000-4000-8000-000000000c09', 'PENDING', now())").param(FakeDownstreams.EVERYDAY)
                .param(FakeDownstreams.SAVINGS).update();
        for (String id : new String[] {HELD, HELD_OTHER}) {
            jdbc.sql("INSERT INTO prc_callback_hold (tenant_id, payment_id, status, call_back_by, hold_expires_at, updated_at) VALUES "
                    + "('bank-a', ?, 'HELD', ?, ?, now())").param(id).param(java.sql.Timestamp.from(Instant.parse("2026-12-15T23:42:00Z")))
                    .param(java.sql.Timestamp.from(Instant.parse("2026-12-16T12:42:00Z"))).update();
        }
        // The limit stood at S$3,000 with S$1,200 used before the S$3,500 payment; the day resets at the next Singapore midnight.
        jdbc.sql("UPDATE prc_payment_case SET limit_rule_set = 'pay-limits', limit_rule_version = 1, limit_outcome = 'DECLINE', "
                + "limit_rule_id = 'LIM-INT-DAILY', limit_daily_minor = 300000, limit_used_minor = 120000, limit_sendable_minor = 180000, "
                + "limit_resets_at = ? WHERE payment_id = 'pmt_01JD00000000000000000000C2'")
                .param(java.sql.Timestamp.from(Instant.parse("2026-11-26T16:00:00Z"))).update();
    }

    private void pending(String id, String orderStatus) {
        jdbc.sql("INSERT INTO prc_payment_case (tenant_id, payment_id, customer_id, payment_type, debtor_account_id, creditor_account_id, "
                        + "amount_minor, currency, uetr, status, created_at) VALUES ('bank-a', ?, 'C-1001', 'INTERNAL_TRANSFER', ?, ?, 100000, 'SGD', ?, "
                        + "'PENDING', now())")
                .params(id, FakeDownstreams.EVERYDAY, FakeDownstreams.SAVINGS, "0b2f6d0a-0000-4000-8000-" + id.substring(id.length() - 12).toLowerCase())
                .update();
        FakeDownstreams.V2 order = new FakeDownstreams.V2();
        order.status = orderStatus;
        downstream.v2.put(id, order);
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
