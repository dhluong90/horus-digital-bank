package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.payments.application.port.out.KillSwitchStore;
import com.horus.bap.payments.domain.model.TypeKillSwitch;
import java.time.Instant;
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

/**
 * The payment types of the profile and their availability (#191). Bank A switches SG_BILL off in its profile; an operator then
 * switches SG_P2P off with the kill switch for bank-a only, so bank-b still sees it.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false",
        "payments.v2.payment-types.SG_BILL.active=false"})
@AutoConfigureMockMvc
class PaymentTypesApiTest {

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
    static class Security {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("tests use the jwt() post processor");
            };
        }
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired KillSwitchStore switches;

    @BeforeEach
    void clean() {
        jdbc.sql("TRUNCATE pay_kill_switch").update();
    }

    private static RequestPostProcessor service(String tenant, String scope) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant)).authorities(new SimpleGrantedAuthority(scope));
    }

    @Test
    void theListShowsEveryTypeAndWhichOnesAreOffForTheTenant() throws Exception {
        switches.upsertSwitch(new TypeKillSwitch("bank-a", "SG_P2P", true, "scheme outage", "chg_1", "op1", "op2", Instant.now()));

        mvc.perform(get("/api/v2/payment-types").with(service("bank-a", "SCOPE_svc:payments.read")))
                .andExpect(status().isOk()).andExpect(openApi().isValid("api/openapi.yaml"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data[?(@.paymentType=='SG_FAST_ACCOUNT')].available").value(true))
                .andExpect(jsonPath("$.data[?(@.paymentType=='SG_P2P')].available").value(false))
                .andExpect(jsonPath("$.data[?(@.paymentType=='SG_BILL')].available").value(false))
                .andExpect(jsonPath("$.data[?(@.paymentType=='SG_P2P')].serviceLevel").value("INSTANT"));

        mvc.perform(get("/api/v2/payment-types").with(service("bank-b", "SCOPE_svc:payments.read")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.paymentType=='SG_P2P')].available").value(true));
    }

    /** #695: payments owns the PayNow kinds of a type; a type with no list shows none. */
    @Test
    void theListGivesThePayNowKindsOfATypeAndNoneForATypeWithoutThem() throws Exception {
        mvc.perform(get("/api/v2/payment-types").with(service("bank-a", "SCOPE_svc:payments.read")))
                .andExpect(status().isOk()).andExpect(openApi().isValid("api/openapi.yaml"))
                .andExpect(jsonPath("$.data[?(@.paymentType=='SG_FAMILY_ALLOWANCE')].proxyMethods[*]").value(org.hamcrest.Matchers.contains("PAYNOW_MOBILE")))
                .andExpect(jsonPath("$.data[?(@.paymentType=='SG_P2P')].proxyMethods[*]")
                        .value(org.hamcrest.Matchers.contains("PAYNOW_MOBILE", "PAYNOW_NRIC", "PAYNOW_UEN", "SGQR")))
                .andExpect(jsonPath("$.data[?(@.paymentType=='SG_FAST_ACCOUNT')].proxyMethods").isEmpty());
    }

    @Test
    void aSwitchUnderOneNameShowsEveryNameOfThatTypeAsUnavailable() throws Exception {
        switches.upsertSwitch(new TypeKillSwitch("bank-a", "SG_FAST", true, "scheme outage", "chg_1", "op1", "op2", Instant.now()));
        switches.upsertSwitch(new TypeKillSwitch("bank-a", "INTERNAL_TRANSFER", true, "scheme outage", "chg_2", "op1", "op2", Instant.now()));

        // The app reads another bank from SG_FAST_ACCOUNT and an own transfer from OWN_TRANSFER.
        mvc.perform(get("/api/v2/payment-types").with(service("bank-a", "SCOPE_svc:payments.read")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.paymentType=='SG_FAST_ACCOUNT')].available").value(false))
                .andExpect(jsonPath("$.data[?(@.paymentType=='OWN_TRANSFER')].available").value(false))
                .andExpect(jsonPath("$.data[?(@.paymentType=='SG_P2P')].available").value(true));
    }

    @Test
    void aCallerWithoutTheReadScopeIsRefused() throws Exception {
        mvc.perform(get("/api/v2/payment-types").with(service("bank-a", "SCOPE_svc:payments.write")))
                .andExpect(status().isForbidden());
    }
}
