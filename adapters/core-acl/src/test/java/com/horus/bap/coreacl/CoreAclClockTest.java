package com.horus.bap.coreacl;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * {@code POST /core/v1/simulator/clock:advance} (#353) against the contract. The clock never goes back, so this class has its own
 * Spring context (its own property below) and the offset it sets does not reach the other core tests.
 */
@SpringBootTest(properties = {"acl.core.backend=simulated", "acl.core.simulated.control-enabled=true", "test.own-context=clock"})
@AutoConfigureMockMvc
@ActiveProfiles("simulator")
class CoreAclClockTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=core_acl");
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

    static final String SPEC = "api/simulator-control.yaml";

    @Autowired MockMvc mvc;

    static RequestPostProcessor operator(String tenant) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant)).authorities(new SimpleGrantedAuthority("SCOPE_svc:core-acl.simulate"));
    }

    String advance(String tenant, String duration, int expected) throws Exception {
        // A request outside the contract's range is not itself valid against it, so only the answers to valid ones are checked.
        var result = mvc.perform(post("/core/v1/simulator/clock:advance").with(operator(tenant)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"durationSeconds\":" + duration + "}")).andExpect(status().is(expected));
        if (expected == 200) {
            result.andExpect(openApi().isValid(SPEC));
        }
        return result.andReturn().getResponse().getContentAsString();
    }

    @Test
    void theClockMovesForwardByTheDurationAndNeverBack() throws Exception {
        String tenant = "bank-" + UUID.randomUUID().toString().substring(0, 8);
        Instant first = Instant.parse(JsonPath.read(advance(tenant, "86400", 200), "$.now"));
        Instant second = Instant.parse(JsonPath.read(advance(tenant, "3600", 200), "$.now"));
        assertThat(Duration.between(first, second)).isBetween(Duration.ofSeconds(3600), Duration.ofSeconds(3610));
        assertThat(Duration.between(Instant.now(), first)).isBetween(Duration.ofSeconds(86390), Duration.ofSeconds(86410));
        assertThat((String) JsonPath.read(advance(tenant, "1", 200), "$.businessDate")).matches("\\d{4}-\\d{2}-\\d{2}");
    }

    @Test
    void aMissingZeroNegativeOrTooLargeDurationIs400() throws Exception {
        String tenant = "bank-" + UUID.randomUUID().toString().substring(0, 8);
        for (String bad : List.of("null", "0", "-1", "2678401")) {
            advance(tenant, bad, 400);
        }
    }

    @Test
    void theControlNeedsTheSimulateScope() throws Exception {
        mvc.perform(post("/core/v1/simulator/clock:advance").with(jwt().jwt(j -> j.claim("tenant_id", "bank-x"))
                        .authorities(new SimpleGrantedAuthority("SCOPE_svc:core-acl.write"))).contentType(MediaType.APPLICATION_JSON)
                .content("{\"durationSeconds\":5}")).andExpect(status().isForbidden());
    }
}
