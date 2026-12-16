package com.horus.bap.customer;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.customer.application.service.NricFingerprint;
import java.util.Map;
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
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false",
        "customer.nric.keys.bank-a=test-key-bank-a", "customer.rescreen.hash-key=test-hash-key-NOT-A-SECRET", "customer.nric.keys.bank-b=test-key-bank-b"})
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

    static final NricFingerprint FINGERPRINT =
            new NricFingerprint(Map.of("bank-a", "test-key-bank-a", "bank-b", "test-key-bank-b"));

    @BeforeEach
    void seed() {
        jdbc.sql("TRUNCATE cus_party, cus_idempotency, cus_outbox CASCADE").update();
        jdbc.sql("""
                INSERT INTO cus_party (tenant_id, party_id, full_name, mobile, nric_hmac)
                VALUES ('bank-a', 'C-1001', 'Satish Kumar', '+6591234567', :a),
                       ('bank-b', 'C-2001', 'Other Tenant', '+6598887777', :b)
                """)
                .param("a", FINGERPRINT.of("bank-a", "S1234567D").orElseThrow())
                .param("b", FINGERPRINT.of("bank-b", "S7654321A").orElseThrow()).update();
    }

    @Test
    void databaseHoldsNoCleartextNric() {
        String held = jdbc.sql("SELECT nric_hmac FROM cus_party WHERE party_id = 'C-1001'").query(String.class).single();
        assertThat(held).isNotEqualTo("S1234567D").doesNotContainIgnoringCase("S1234567D").matches("[0-9a-f]{64}");
        assertThat(jdbc.sql("SELECT count(*) FROM information_schema.columns WHERE table_name = 'cus_party' AND column_name = 'nric'")
                .query(Integer.class).single()).isZero();
        assertThat(FINGERPRINT.of("bank-a", " s1234567d ")).contains(held);
        assertThat(FINGERPRINT.of("bank-b", "S1234567D")).isNotEqualTo(FINGERPRINT.of("bank-a", "S1234567D"));
    }

    @Test
    void tenantWithoutAKeyAnswersNo() {
        assertThat(new NricFingerprint(Map.of()).matches("bank-a", "S1234567D", FINGERPRINT.of("bank-a", "S1234567D").get())).isFalse();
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
