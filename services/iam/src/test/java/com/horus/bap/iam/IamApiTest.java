package com.horus.bap.iam;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.lessThan;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.context.ActiveProfiles;
import com.horus.bap.iam.config.SimulatorGuard;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(properties = {
    "horus.events.relay-enabled=false",
    "spring.kafka.admin.fail-fast=false",
    "spring.kafka.admin.auto-create=false",
    "horus.iam.step-up.binding-key=test-binding-key-test-binding-key-0001"
})
@ActiveProfiles(SimulatorGuard.PROFILE)
@AutoConfigureMockMvc
class IamApiTest {

    private static final String SPEC = "api/openapi.yaml";
    private static final String OLD_DEVICE = "dev_01JD00000000000000000001";
    private static final String RECENT_DEVICE = "dev_01JD00000000000000000002";

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void db(DynamicPropertyRegistry r) {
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
                throw new IllegalStateException("tests use jwt() post processor");
            };
        }
    }

    @Autowired
    private MockMvc mvc;

    @Test
    void returnsOldAndRecentDeviceFactsForTenantAndParty() throws Exception {
        String twelveHoursAgo = Instant.now().minus(12, ChronoUnit.HOURS).toString();

        mvc.perform(get("/api/v1/parties/C-1001/devices/{deviceId}/facts", OLD_DEVICE)
                .with(svcRead("bank-a")))
            .andExpect(status().isOk())
            .andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.deviceId").value(OLD_DEVICE))
            .andExpect(jsonPath("$.partyId").value("C-1001"))
            .andExpect(jsonPath("$.status").value("ACTIVE"))
            .andExpect(jsonPath("$.activatedAt", lessThan(twelveHoursAgo)));

        mvc.perform(get("/api/v1/parties/C-1001/devices/{deviceId}/facts", RECENT_DEVICE)
                .with(svcRead("bank-a")))
            .andExpect(status().isOk())
            .andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.deviceId").value(RECENT_DEVICE))
            .andExpect(jsonPath("$.partyId").value("C-1001"))
            .andExpect(jsonPath("$.status").value("ACTIVE"))
            .andExpect(jsonPath("$.activatedAt", greaterThan(twelveHoursAgo)));
    }

    @Test
    void returnsNotFoundForMissingWrongPartyOrWrongTenant() throws Exception {
        mvc.perform(get("/api/v1/parties/C-1001/devices/dev_missing/facts")
                .with(svcRead("bank-a")))
            .andExpect(status().isNotFound())
            .andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.code").value("DEVICE_NOT_FOUND"));

        mvc.perform(get("/api/v1/parties/C-1002/devices/{deviceId}/facts", OLD_DEVICE)
                .with(svcRead("bank-a")))
            .andExpect(status().isNotFound())
            .andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.code").value("DEVICE_NOT_FOUND"));

        mvc.perform(get("/api/v1/parties/C-1001/devices/{deviceId}/facts", OLD_DEVICE)
                .with(svcRead("bank-b")))
            .andExpect(status().isNotFound())
            .andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.code").value("DEVICE_NOT_FOUND"));
    }

    @Test
    void rejectsTokensMissingRequiredScope() throws Exception {
        var noScope = jwt().jwt(j -> j.claim("tenant_id", "bank-a"));
        mvc.perform(get("/api/v1/parties/C-1001/devices/{deviceId}/facts", OLD_DEVICE)
                .with(noScope))
            .andExpect(status().isForbidden());
    }

    private static RequestPostProcessor svcRead(String tenant) {
        return jwt()
            .jwt(j -> j.claim("tenant_id", tenant))
            .authorities(new SimpleGrantedAuthority("SCOPE_svc:iam.read"));
    }
}
