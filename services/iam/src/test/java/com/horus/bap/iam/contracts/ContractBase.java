package com.horus.bap.iam.contracts;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import io.restassured.module.mockmvc.RestAssuredMockMvc;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Producer contract base for the edge payment-process to iam (W75). Runs on a real PostgreSQL with seeded devices. */
@SpringBootTest(properties = {
        "horus.events.relay-enabled=false",
        "spring.kafka.admin.fail-fast=false",
        "spring.kafka.admin.auto-create=false"
})
public abstract class ContractBase {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=iam");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
        r.add("spring.flyway.locations", () -> "classpath:db/migration,classpath:db/seed");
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

    @Autowired WebApplicationContext context;

    @BeforeEach
    void givenState() {
        var service = jwt().jwt(j -> j.claim("tenant_id", "bank-a"))
                .authorities(new SimpleGrantedAuthority("SCOPE_svc:iam.read"));
        var mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity())
                .defaultRequest(get("/").with(service)).build();
        RestAssuredMockMvc.mockMvc(mvc);
    }
}
