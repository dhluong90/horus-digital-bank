package com.horus.bap.customer;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Satish (C-1001) holds mobile +6591234567 and NRIC S1234567D; the check answers yes or no and never returns either (#295). */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false"})
@AutoConfigureMockMvc
class ProxyOwnershipApiTest {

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
    void seed() {
        jdbc.sql("TRUNCATE cus_party, cus_idempotency, cus_outbox").update();
        jdbc.sql("""
                INSERT INTO cus_party (tenant_id, party_id, full_name, mobile, nric)
                VALUES ('bank-a', 'C-1001', 'Satish Kumar', '+6591234567', 'S1234567D'),
                       ('bank-b', 'C-2001', 'Other Tenant', '+6598887777', 'S7654321A')
                """).update();
    }

    static RequestPostProcessor reader(String tenant) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant)).authorities(new SimpleGrantedAuthority("SCOPE_svc:customer.read"));
    }

    private org.springframework.test.web.servlet.ResultActions check(String tenant, String party, String body) throws Exception {
        return mvc.perform(post("/api/v1/parties/" + party + "/proxy-ownership-checks").with(reader(tenant))
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void ownMobileAndNricAreOwned() throws Exception {
        check("bank-a", "C-1001", "{\"proxyType\":\"MOBILE\",\"proxyValue\":\"+6591234567\"}")
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.owned").value(true));
        check("bank-a", "C-1001", "{\"proxyType\":\"NRIC\",\"proxyValue\":\"s1234567d\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.owned").value(true));
    }

    @Test
    void someoneElsesNumberIsNotOwned() throws Exception {
        check("bank-a", "C-1001", "{\"proxyType\":\"MOBILE\",\"proxyValue\":\"+6598887777\"}")
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.owned").value(false));
        check("bank-a", "C-1001", "{\"proxyType\":\"NRIC\",\"proxyValue\":\"S7654321A\"}")
                .andExpect(jsonPath("$.owned").value(false));
    }

    @Test
    void unknownPartyOrAnotherTenantsPartyIs404AndUenIsRefused() throws Exception {
        check("bank-a", "C-2001", "{\"proxyType\":\"MOBILE\",\"proxyValue\":\"+6598887777\"}")
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("PARTY_NOT_FOUND"));
        check("bank-a", "C-1001", "{\"proxyType\":\"UEN\",\"proxyValue\":\"201912345A\"}")
                .andExpect(status().isUnprocessableContent());
    }
}
