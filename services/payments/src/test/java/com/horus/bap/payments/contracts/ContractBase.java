package com.horus.bap.payments.contracts;

import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.horus.bap.payments.application.port.out.CoreHolds;
import com.horus.bap.payments.application.port.out.CustomerStepUp;
import com.horus.bap.payments.application.port.out.CustomerStepUp.Consumed;
import com.horus.bap.payments.application.port.out.CustomerStepUp.Refused;
import com.horus.bap.payments.application.port.out.PaymentHub;
import io.restassured.module.mockmvc.RestAssuredMockMvc;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Producer base of the edge payment-process to payments for signing an order (#409, ADR-0010). Three S$1,000.00 orders of
 * Satish Kumar (C-1001) wait in PENDING_AUTH. iam is replaced at its port and answers by token: one verified, one refused, and
 * one that finds iam down. The call carries the token of the process's service client, as payment-process sends it.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false"})
public abstract class ContractBase {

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
    static class StubJwt {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("contract tests use the jwt() post processor");
            };
        }
    }

    static final String TOKEN_OK = "sut_contractsignokcontractsignokcontractsignok";
    static final String TOKEN_REFUSED = "sut_contractsignrefusedcontractsignrefusedcont";
    static final String TOKEN_IAM_DOWN = "sut_contractsigniamdowncontractsigniamdowncon";

    @Autowired WebApplicationContext context;
    @Autowired JdbcClient jdbc;
    @MockitoBean CustomerStepUp iam;
    @MockitoBean PaymentHub hub;
    @MockitoBean CoreHolds holds;

    @BeforeEach
    void givenOrdersWaitingForTheCustomer() throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).defaultRequest(post("/").with(callerToken())).build();
        RestAssuredMockMvc.mockMvc(mvc);

        jdbc.sql("TRUNCATE pay_order, pay_idempotency, pay_outbox, pay_hub_inbox, pay_step_up_use, pay_rule_decision").update();
        reset(iam);
        when(iam.consume(anyString(), anyString(), anyString(), eq(TOKEN_OK), anyString(), anyMap()))
                .thenReturn(new Consumed("sup_01JZ00000000000000000000C9", "PASSKEY", Instant.parse("2026-12-11T09:00:00Z")));
        when(iam.consume(anyString(), anyString(), anyString(), eq(TOKEN_REFUSED), anyString(), anyMap()))
                .thenReturn(new Refused("STEP_UP_INVALID"));
        when(iam.consume(anyString(), anyString(), anyString(), eq(TOKEN_IAM_DOWN), anyString(), anyMap()))
                .thenThrow(new CustomerStepUp.Unavailable("iam answered 503", null));

        for (String id : new String[] {"pmt_01JD0000000000000000000CS1", "pmt_01JD0000000000000000000CS2", "pmt_01JD0000000000000000000CS3"}) {
            waitForTheCustomer(mvc, id);
        }
    }

    /** The token a contract group's calls carry by default; a group whose caller holds other scopes overrides it. */
    protected RequestPostProcessor callerToken() {
        return jwtService();
    }

    private void waitForTheCustomer(org.springframework.test.web.servlet.MockMvc mvc, String id) throws Exception {
        mvc.perform(post("/api/v2/payment-orders").with(jwtService()).header("Idempotency-Key", "c-" + id)
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"paymentId":"%s","paymentType":"INTERNAL_TRANSFER","partyId":"C-1001",
                         "debtorAccount":{"accountId":"100-200001-1","name":"Satish Kumar"},
                         "amount":{"currency":"SGD","amountMinor":100000},
                         "creditor":{"kind":"ACCOUNT","accountNumber":"100-300001-1"},
                         "remittance":{"unstructured":"Rent December"},
                         "uetr":"7c9e6679-7425-40de-944b-e07fc1f90ae7","endToEndId":"%s"}""".formatted(id, id.substring(id.length() - 12))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isCreated());
        mvc.perform(post("/api/v2/payment-orders/" + id + ":validate").with(jwtService()).header("Idempotency-Key", "v-" + id)
                .contentType(MediaType.APPLICATION_JSON).content("{}"));
        mvc.perform(post("/api/v2/payment-orders/" + id + ":request-authorisation").with(jwtService())
                .header("Idempotency-Key", "r-" + id)).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                .jsonPath("$.status").value("PENDING_AUTH"));
    }

    static RequestPostProcessor jwtService() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.write"),
                new SimpleGrantedAuthority("SCOPE_svc:payments.read"));
    }
}
