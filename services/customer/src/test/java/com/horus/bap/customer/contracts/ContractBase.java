package com.horus.bap.customer.contracts;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.horus.bap.customer.application.port.out.NotificationPort;
import io.restassured.module.mockmvc.RestAssuredMockMvc;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;

import javax.sql.DataSource;

/**
 * Producer contract base for the edge payment-process to customer (W75). Runs on a real PostgreSQL with seeded demo data
 * and stubbed notification dispatch.
 */
@SpringBootTest(properties = {
        "horus.events.relay-enabled=false",
        "spring.kafka.admin.fail-fast=false",
        "customer.rescreen.hash-key=test-hash-key-NOT-A-SECRET",
        "spring.kafka.admin.auto-create=false"
})
public abstract class ContractBase {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=customer");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
        r.add("spring.flyway.locations", () -> "classpath:db/migration,classpath:db/seed");
    }

    @TestConfiguration
    static class Fakes {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("contract tests use the jwt() post processor");
            };
        }

        @Bean
        @Primary
        NotificationPort fakeNotify() {
            return (key, command) -> new NotificationPort.NotificationReceipt(
                    "NTF-000001", "SENT", Instant.parse("2026-12-01T09:00:00Z"));
        }
    }

    @Autowired WebApplicationContext context;
    @Autowired JdbcClient jdbc;
    @Autowired DataSource dataSource;

    @BeforeEach
    void givenState() {
        jdbc.sql("TRUNCATE cus_alert, cus_payee, cus_account_relationship, cus_party, cus_idempotency, cus_outbox CASCADE").update();
        new ResourceDatabasePopulator(new ClassPathResource("db/seed/R__demo_seed.sql")).execute(dataSource);
        var service = jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:customer.read"),
                new SimpleGrantedAuthority("SCOPE_svc:customer.write"),
                new SimpleGrantedAuthority("SCOPE_svc:on-behalf"));
        var mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity())
                .defaultRequest(get("/").with(service)).build();
        RestAssuredMockMvc.mockMvc(mvc);
    }
}
