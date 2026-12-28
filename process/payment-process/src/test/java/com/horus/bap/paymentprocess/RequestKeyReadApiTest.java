package com.horus.bap.paymentprocess;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.web.Idempotency;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** What became of a request key: the app that lost the answer to a start asks, and only its own customer's key answers. */
@SpringBootTest(properties = {"payment-process.downstream.payments-url=http://unused", "payment-process.downstream.ledger-url=http://unused"})
@ActiveProfiles("dev")
@AutoConfigureMockMvc
class RequestKeyReadApiTest {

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
                throw new IllegalStateException("tests use the jwt() post processor");
            };
        }
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;

    Idempotency keys;

    @BeforeEach
    void clean() {
        jdbc.sql("DELETE FROM prc_idempotency").update();
        keys = new Idempotency(jdbc, "prc_idempotency");
    }

    private ResultActions read(String tenant, String customer, String key) throws Exception {
        return mvc.perform(get("/process/v1/payments/requests/" + key)
                .with(ExchangedTokens.jwt(tenant, customer).authorities(new SimpleGrantedAuthority("SCOPE_svc:payment.read"))));
    }

    private void started(String tenant, String customer, String key, String paymentId) {
        keys.claim(tenant, "startPayment:" + customer, key, Idempotency.hash("transfer"));
        keys.complete(tenant, "startPayment:" + customer, key, 202, "{\"paymentId\":\"" + paymentId + "\",\"status\":\"PENDING\"}");
    }

    @Test
    void aStartedKeyAnswersStartedWithThePaymentIdAndIsNeverCached() throws Exception {
        started("bank-a", "C-1001", "k-1", "pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFB");

        read("bank-a", "C-1001", "k-1").andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.state").value("STARTED")).andExpect(jsonPath("$.paymentId").value("pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFB"));
    }

    @Test
    void aKeyNeverUsedAnswersNoneWithStatus200() throws Exception {
        read("bank-a", "C-1001", "k-unknown").andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.state").value("NONE")).andExpect(jsonPath("$.paymentId").doesNotExist());
    }

    @Test
    void anotherCustomersKeyAndAnotherTenantsKeyAreNone() throws Exception {
        started("bank-a", "C-1001", "k-2", "pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFB");

        read("bank-a", "C-1002", "k-2").andExpect(status().isOk()).andExpect(jsonPath("$.state").value("NONE"))
                .andExpect(jsonPath("$.paymentId").doesNotExist());
        read("bank-b", "C-1001", "k-2").andExpect(status().isOk()).andExpect(jsonPath("$.state").value("NONE"));
    }

    @Test
    void aClaimStillRunningAnswersInProgressAndTheReadNeitherTakesItNorFreesIt() throws Exception {
        keys.claim("bank-a", "startPayment:C-1001", "k-3", Idempotency.hash("transfer"));
        jdbc.sql("UPDATE prc_idempotency SET claimed_at = now() - interval '31 seconds' WHERE idem_key = 'k-3'").update();

        read("bank-a", "C-1001", "k-3").andExpect(status().isOk()).andExpect(jsonPath("$.state").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.paymentId").doesNotExist());
        read("bank-a", "C-1001", "k-3").andExpect(jsonPath("$.state").value("IN_PROGRESS"));
        // The read did not touch the claim: it is still as old as it was, so a new request may still take it over.
        org.assertj.core.api.Assertions.assertThat(jdbc.sql("SELECT claimed_at < now() - interval '30 seconds' FROM prc_idempotency WHERE idem_key = 'k-3'")
                .query(Boolean.class).single()).isTrue();
    }

    @Test
    void aClaimTakenOverByANewRequestStaysInProgressUntilTheNewOwnerStoresItsAnswer() throws Exception {
        keys.claim("bank-a", "startPayment:C-1001", "k-4", Idempotency.hash("transfer"));
        jdbc.sql("UPDATE prc_idempotency SET claimed_at = now() - interval '31 seconds' WHERE idem_key = 'k-4'").update();
        keys.claim("bank-a", "startPayment:C-1001", "k-4", Idempotency.hash("transfer")); // the new owner

        read("bank-a", "C-1001", "k-4").andExpect(jsonPath("$.state").value("IN_PROGRESS"));
        keys.complete("bank-a", "startPayment:C-1001", "k-4", 202, "{\"paymentId\":\"pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFC\"}");
        read("bank-a", "C-1001", "k-4").andExpect(jsonPath("$.state").value("STARTED"))
                .andExpect(jsonPath("$.paymentId").value("pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFC"));
    }

    @Test
    void theReadNeedsTheReadScopeAndACustomer() throws Exception {
        mvc.perform(get("/process/v1/payments/requests/k-5").with(ExchangedTokens.jwt("bank-a", "C-1001"))).andExpect(status().isForbidden());
        mvc.perform(get("/process/v1/payments/requests/k-5")).andExpect(status().isUnauthorized());
    }

    @Test
    void anAnswerThatNamesNoPaymentIsAnErrorNotNone() throws Exception {
        keys.claim("bank-a", "startPayment:C-1001", "k-6", Idempotency.hash("transfer"));
        keys.complete("bank-a", "startPayment:C-1001", "k-6", 202, "{\"status\":\"PENDING\"}");

        read("bank-a", "C-1001", "k-6").andExpect(status().is5xxServerError());
    }
}
