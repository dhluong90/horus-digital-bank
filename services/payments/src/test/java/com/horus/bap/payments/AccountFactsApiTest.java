package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.CoreAccounts.CoreUnavailable;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.domain.model.AccountFacts;
import java.util.List;
import java.util.Optional;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Account facts read from the bank's core through core-acl (D-080, #355). Satish Kumar (C-1001) owns everyday account
 * 100-200001-1 in SGD at bank-a.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false"})
@AutoConfigureMockMvc
class AccountFactsApiTest {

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

    static final String SPEC = "api/openapi.yaml";
    static final String SATISH_EVERYDAY = "100-200001-1";

    @Autowired MockMvc mvc;
    @MockitoBean CoreAccounts core;
    @MockitoBean PaymentHub hub;

    static RequestPostProcessor service(String tenant, String scope) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant)).authorities(new SimpleGrantedAuthority(scope));
    }

    @Test
    void theFactsComeFromTheCoreInTheTenantOfTheTokenWithoutABalance() throws Exception {
        when(core.facts("bank-a", SATISH_EVERYDAY)).thenReturn(Optional.of(
                new AccountFacts(SATISH_EVERYDAY, "C-1001", "EVERYDAY", "SGD", "ACTIVE", List.of())));
        mvc.perform(get("/api/v1/accounts/" + SATISH_EVERYDAY + "/facts").with(service("bank-a", "SCOPE_svc:payments.read")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.partyId").value("C-1001"))
                .andExpect(jsonPath("$.productCode").value("EVERYDAY"))
                .andExpect(jsonPath("$.currency").value("SGD"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.balance").doesNotExist())
                .andExpect(jsonPath("$.availableBalance").doesNotExist());
    }

    @Test
    void anAccountTheCoreDoesNotKnowIs404AndADownCoreIs503() throws Exception {
        when(core.facts("bank-a", "100-999999-9")).thenReturn(Optional.empty());
        mvc.perform(get("/api/v1/accounts/100-999999-9/facts").with(service("bank-a", "SCOPE_svc:payments.read")))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
        when(core.facts("bank-a", SATISH_EVERYDAY)).thenThrow(new CoreUnavailable("core-acl did not answer", null));
        mvc.perform(get("/api/v1/accounts/" + SATISH_EVERYDAY + "/facts").with(service("bank-a", "SCOPE_svc:payments.read")))
                .andExpect(status().isServiceUnavailable()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("CORE_UNAVAILABLE"));
    }

    @Test
    void theReadNeedsThePaymentsReadScopeAndCannotBePointedAtAnotherTenant() throws Exception {
        mvc.perform(get("/api/v1/accounts/" + SATISH_EVERYDAY + "/facts").with(service("bank-a", "SCOPE_svc:payments.write")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/accounts/" + SATISH_EVERYDAY + "/facts").with(service("bank-a", "SCOPE_svc:payments.read"))
                        .header("X-Tenant-Id", "bank-b"))
                .andExpect(status().isForbidden());
        verify(core, never()).facts(anyString(), anyString());
    }
}
