package com.horus.bap.ledger.contracts;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.horus.bap.ledger.FakeCore;
import io.restassured.module.mockmvc.RestAssuredMockMvc;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Base of the generated producer tests for the edge payment-process to ledger (D-052). The real ledger service runs on a
 * real PostgreSQL with a fake bank core; the calls carry the service token payment-process presents.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false", "spring.kafka.admin.auto-create=false"})
public abstract class ContractBase {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    static final String SATISH_EVERYDAY = "acc_01JD00000000000000000000A1";
    static final String HELD = "hld_01JD0000000000000000000H01";

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=ledger");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
        r.add("spring.flyway.locations", () -> "classpath:db/migration,classpath:db/seed");
    }

    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        FakeCore fakeCore() {
            return new FakeCore();
        }

        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("contract tests use the jwt() post processor");
            };
        }
    }

    @Autowired WebApplicationContext context;
    @Autowired FakeCore core;
    @Autowired JdbcClient jdbc;

    @BeforeEach
    void givenState() throws Exception {
        core.reset();
        jdbc.sql("TRUNCATE led_journal_line, led_journal, led_hold_audit, led_hold, led_idempotency, led_outbox").update();
        var service = jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:ledger.write"), new SimpleGrantedAuthority("SCOPE_svc:ledger.read"));
        var mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity())
                .defaultRequest(post("/").with(service)).build();
        RestAssuredMockMvc.mockMvc(mvc);

        // Given state for capture_hold: a S$200.00 hold on Satish's Everyday account with a known id.
        String placed = mvc.perform(post("/api/v1/holds").with(service).header("Idempotency-Key", "given-hold")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"paymentId\":\"pmt_01JD00000000000000000000P0\",\"accountId\":\"" + SATISH_EVERYDAY
                                + "\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":20000}}"))
                .andReturn().getResponse().getContentAsString();
        String generated = com.jayway.jsonpath.JsonPath.read(placed, "$.holdId");
        jdbc.sql("UPDATE led_hold SET hold_id = ? WHERE hold_id = ?").params(HELD, generated).update();
        // A producer test must not leave the given hold's idempotency record behind for a contract with the same key.
        jdbc.sql("TRUNCATE led_idempotency").update();
    }
}
