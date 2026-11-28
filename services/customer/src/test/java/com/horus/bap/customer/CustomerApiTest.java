package com.horus.bap.customer;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Customer service API tests backed by real PostgreSQL and Swagger Request Validator contract validation. */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false"})
@AutoConfigureMockMvc
class CustomerApiTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=customer");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @TestConfiguration
    static class Fakes {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("tests use jwt() post processor");
            };
        }
    }

    static final String SPEC = "api/openapi.yaml";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;

    @BeforeEach
    void reset() {
        jdbc.sql("TRUNCATE cus_party, cus_idempotency, cus_outbox").update();
        jdbc.sql("""
                INSERT INTO cus_party (tenant_id, party_id, full_name, status, kyc_state, segment, restricted, channel)
                VALUES
                  ('bank-a', 'C-1001', 'Satish Kumar', 'ACTIVE', 'CURRENT', 'PRESTIGE', false, 'PWA'),
                  ('bank-a', 'C-1003', 'Restricted Party', 'SUSPENDED', 'EXPIRED', 'BASIC_ONLY', true, 'PWA'),
                  ('bank-b', 'C-1001', 'Other Tenant Party', 'ACTIVE', 'CURRENT', 'RETAIL', false, 'API')
                """).update();
    }

    static RequestPostProcessor reader(String tenant) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant)).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:customer.read"));
    }

    @Test
    void returnsPartyStatusKycStateAndSegmentForSeededParty() throws Exception {
        mvc.perform(get("/api/v1/parties/C-1001/payment-facts").with(reader("bank-a")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.partyId").value("C-1001"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.kycState").value("CURRENT"))
                .andExpect(jsonPath("$.segment").value("PRESTIGE"))
                .andExpect(jsonPath("$.restricted").value(false))
                .andExpect(jsonPath("$.channel").value("PWA"));

        mvc.perform(get("/api/v1/parties/C-1003/payment-facts").with(reader("bank-a")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("SUSPENDED"))
                .andExpect(jsonPath("$.kycState").value("EXPIRED"))
                .andExpect(jsonPath("$.segment").value("BASIC_ONLY"))
                .andExpect(jsonPath("$.restricted").value(true));

        mvc.perform(get("/api/v1/parties/C-1001/payment-facts").with(reader("bank-b")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.segment").value("RETAIL"))
                .andExpect(jsonPath("$.channel").value("API"));
    }

    @Test
    void unknownPartyOrWrongTenantReturns404() throws Exception {
        mvc.perform(get("/api/v1/parties/C-9999/payment-facts").with(reader("bank-a")))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("PARTY_NOT_FOUND"));
    }

    @Test
    void missingScopeIsForbidden() throws Exception {
        var noScope = jwt().jwt(j -> j.claim("tenant_id", "bank-a"));
        mvc.perform(get("/api/v1/parties/C-1001/payment-facts").with(noScope))
                .andExpect(status().isForbidden());
    }
}
