package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * #309 D4, D-110 condition 8. Satish (C-1001) moves S$500.00 from his Everyday account to his Savings account; payment-process decides
 * EXEMPT_OWN_ACCOUNT and payments writes the audit row and the event. A retry writes nothing twice; an order that is not his own move
 * between those two accounts, or a pay-anyone payment type, is refused.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false"})
@AutoConfigureMockMvc
class ScreeningExemptionApiTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=payments");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @TestConfiguration
    static class Security {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("tests use the jwt() post processor");
            };
        }
    }

    static final String SPEC = "api/openapi.yaml";
    static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;

    String payment;

    @BeforeEach
    void fresh() {
        // The audit table can never be cleared, so each test has its own payment.
        payment = "pmt_01JD0000000000000000" + String.format("%06d", 500 + SEQ.incrementAndGet());
        jdbc.sql("DELETE FROM pay_idempotency").update();
    }

    static RequestPostProcessor process() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").subject("payment-process-svc"))
                .authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.write"));
    }

    private void order(String type, String party, String debtor, String creditor) {
        jdbc.sql("""
                INSERT INTO pay_order (tenant_id, payment_id, payment_type, party_id, debtor_account_id, creditor_account_id, amount_minor,
                    currency, uetr, status, business_date, created_at, updated_at, api_version)
                VALUES ('bank-a', ?, ?, ?, ?, ?, 50000, 'SGD', '7c9e6679-7425-40de-944b-e07fc1f90ae7', 'VALIDATED', current_date, ?, ?, 2)""")
                .params(payment, type, party, debtor, creditor, Timestamp.from(Instant.now()), Timestamp.from(Instant.now())).update();
    }

    private ResultActions record(String key, String debtor, String creditor) throws Exception {
        String body = """
                {"paymentId":"%s","customerId":"C-1001","debtorAccountId":"%s","creditorAccountId":"%s",
                 "ruleId":"SCR-OWN-ACCOUNT-EXEMPT","ownAccountProducts":["EVERYDAY","SAVINGS"]}""".formatted(payment, debtor, creditor);
        return mvc.perform(post("/api/v1/screening-exemptions").with(process()).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(openApi().isValid(SPEC));
    }

    private int rows() {
        return jdbc.sql("SELECT count(*) FROM pay_screening_exemption WHERE payment_id = ?").param(payment).query(Integer.class).single();
    }

    private int events() {
        return jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.order.screening-exempted.v1' AND event_key LIKE ?")
                .param("%" + payment).query(Integer.class).single();
    }

    @Test
    void writesTheAuditRowAndTheEvent() throws Exception {
        order("OWN_TRANSFER", "C-1001", "acc-everyday", "acc-savings");

        record("k1", "acc-everyday", "acc-savings").andExpect(status().isCreated())
                .andExpect(jsonPath("$.screening").value("EXEMPT_OWN_ACCOUNT"))
                .andExpect(jsonPath("$.customerId").value("C-1001"))
                .andExpect(jsonPath("$.debtorAccountId").value("acc-everyday"))
                .andExpect(jsonPath("$.creditorAccountId").value("acc-savings"))
                .andExpect(jsonPath("$.ownAccountProducts[0]").value("EVERYDAY"));

        assertThat(rows()).isEqualTo(1);
        assertThat(events()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT payload::text FROM pay_outbox WHERE event_type = 'payments.order.screening-exempted.v1' AND event_key LIKE ?")
                .param("%" + payment).query(String.class).single())
                .contains("EXEMPT_OWN_ACCOUNT", "C-1001", "acc-everyday", "acc-savings", "EVERYDAY", "SAVINGS", "SCR-OWN-ACCOUNT-EXEMPT");
    }

    @Test
    void aRetryWritesNothingTwice() throws Exception {
        order("INTERNAL_TRANSFER", "C-1001", "acc-everyday", "acc-savings");

        record("k1", "acc-everyday", "acc-savings").andExpect(status().isCreated());
        // The same key replays the stored answer; a new key (a step retry) returns the existing record.
        record("k1", "acc-everyday", "acc-savings").andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"));
        record("k2", "acc-everyday", "acc-savings").andExpect(status().isCreated());

        assertThat(rows()).isEqualTo(1);
        assertThat(events()).isEqualTo(1);
    }

    @Test
    void theAuditRowCannotBeChanged() throws Exception {
        order("OWN_TRANSFER", "C-1001", "acc-everyday", "acc-savings");
        record("k1", "acc-everyday", "acc-savings").andExpect(status().isCreated());

        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> jdbc.sql("DELETE FROM pay_screening_exemption WHERE payment_id = ?").param(payment).update())
                .hasMessageContaining("append-only");
    }

    @Test
    void aPayAnyonePaymentTypeIsRefused() throws Exception {
        // The creditor account id of a pay-anyone order is a derived key, not an account of the customer's: never exempt.
        order("SG_FAST_ACCOUNT", "C-1001", "acc-everyday", "acc-savings");

        record("k1", "acc-everyday", "acc-savings").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("SCREENING_EXEMPTION_NOT_APPLICABLE"));

        assertThat(rows()).isZero();
        assertThat(events()).isZero();
    }

    @Test
    void anOrderForOtherAccountsIsRefused() throws Exception {
        order("OWN_TRANSFER", "C-1001", "acc-everyday", "acc-savings");

        record("k1", "acc-everyday", "acc-someone-else").andExpect(status().isUnprocessableEntity());

        assertThat(rows()).isZero();
    }

    @Test
    void anUnknownOrderIsNotFound() throws Exception {
        record("k1", "acc-everyday", "acc-savings").andExpect(status().isNotFound());
        assertThat(rows()).isZero();
    }
}
