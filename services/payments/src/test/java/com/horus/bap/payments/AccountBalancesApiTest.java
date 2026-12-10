package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.CoreAccounts.CoreUnavailable;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.domain.model.AccountBalance;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The balances query (D-098, #403). Satish Kumar (C-1001) owns Everyday 100-200001-1 (SGD 5,000.00) and Savings
 * 100-200002-9 (SGD 10,000.00) at bank-a; Rohan Nair (C-1002) owns 100-300001-5. Balances come from the core on every call.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false",
        "payments.v2.balances.deadline=PT0.3S"})
@AutoConfigureMockMvc
class AccountBalancesApiTest {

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
    static final String SCOPE = "SCOPE_svc:payments.balances.read";
    static final String EVERYDAY = "100-200001-1";
    static final String SAVINGS = "100-200002-9";
    static final String ROHAN = "100-300001-5";
    static final Instant READ_AT = Instant.parse("2026-12-11T09:00:00Z");

    @Autowired MockMvc mvc;
    @MockitoBean CoreAccounts core;
    @MockitoBean PaymentHub hub;

    /** customer-bff's service token with no customer named. */
    static RequestPostProcessor service(String scope) {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(new SimpleGrantedAuthority(scope),
                new SimpleGrantedAuthority("SCOPE_svc:on-behalf"));
    }

    /** customer-bff's service token acting for {@code customer} in {@code X-Customer-Id}. */
    static RequestPostProcessor bffFor(String scope, String customer) {
        RequestPostProcessor token = service(scope);
        return request -> {
            request.addHeader("X-Customer-Id", customer);
            return token.postProcessRequest(request);
        };
    }

    /** customer-bff acting for Satish. */
    static RequestPostProcessor bff(String scope) {
        return bffFor(scope, "C-1001");
    }

    static AccountBalance core(String id, String owner, String product, long balance, long available) {
        return new AccountBalance(id, owner, product, "SGD", Money.ofMinor("SGD", balance), Money.ofMinor("SGD", available), READ_AT);
    }

    static MockHttpServletRequestBuilder query(String body) {
        return post("/api/v1/accounts/balances:query").contentType(MediaType.APPLICATION_JSON).content(body);
    }

    @Test
    void onlyTheAccountsTheCoreSaysTheCustomerOwnsAreAnsweredInTheTenantOfTheToken() throws Exception {
        when(core.balance("bank-a", EVERYDAY)).thenReturn(Optional.of(core(EVERYDAY, "C-1001", "EVERYDAY", 500000, 480000)));
        when(core.balance("bank-a", SAVINGS)).thenReturn(Optional.of(core(SAVINGS, "C-1001", "SAVINGS", 1000000, 1000000)));
        when(core.balance("bank-a", ROHAN)).thenReturn(Optional.of(core(ROHAN, "C-1002", "EVERYDAY", 30000, 30000)));
        when(core.balance("bank-a", "100-999999-9")).thenReturn(Optional.empty());
        mvc.perform(query("{\"customerId\":\"C-1001\",\"accountIds\":[\"" + EVERYDAY + "\",\"" + ROHAN + "\",\"100-999999-9\",\""
                        + SAVINGS + "\"]}").with(bff(SCOPE)))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].accountId").value(EVERYDAY))
                .andExpect(jsonPath("$.data[0].productCode").value("EVERYDAY"))
                .andExpect(jsonPath("$.data[0].balance.amountMinor").value(500000))
                .andExpect(jsonPath("$.data[0].available.amountMinor").value(480000))
                .andExpect(jsonPath("$.data[0].asOf").value("2026-12-11T09:00:00Z"))
                .andExpect(jsonPath("$.data[1].accountId").value(SAVINGS))
                .andExpect(jsonPath("$.data[1].balance.currency").value("SGD"))
                .andExpect(jsonPath("$.data[*].ownerId").doesNotExist());
    }

    @Test
    void anAccountWithNoOwnerAtTheCoreMatchesNobody() throws Exception {
        when(core.balance("bank-a", EVERYDAY)).thenReturn(Optional.of(core(EVERYDAY, null, "EVERYDAY", 500000, 500000)));
        mvc.perform(query("{\"customerId\":\"C-1001\",\"accountIds\":[\"" + EVERYDAY + "\"]}").with(bff(SCOPE)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void aCoreThatDoesNotAnswerIs503WithNoBalance() throws Exception {
        when(core.balance("bank-a", EVERYDAY)).thenThrow(new CoreUnavailable("core-acl did not answer", null));
        mvc.perform(query("{\"customerId\":\"C-1001\",\"accountIds\":[\"" + EVERYDAY + "\"]}").with(bff(SCOPE)))
                .andExpect(status().isServiceUnavailable()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("CORE_UNAVAILABLE"))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    void fiftyOneIdsADuplicateOrNoCustomerAre422BeforeTheCoreIsCalled() throws Exception {
        String fiftyOne = IntStream.rangeClosed(1, 51).mapToObj(i -> "\"100-2" + String.format("%05d", i) + "-1\"")
                .collect(Collectors.joining(","));
        mvc.perform(query("{\"customerId\":\"C-1001\",\"accountIds\":[" + fiftyOne + "]}").with(bff(SCOPE)))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(query("{\"customerId\":\"C-1001\",\"accountIds\":[\"" + EVERYDAY + "\",\"" + EVERYDAY + "\"]}").with(bff(SCOPE)))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(query("{\"accountIds\":[\"" + EVERYDAY + "\"]}").with(bff(SCOPE)))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        verify(core, never()).balance(anyString(), anyString());
    }

    @Test
    void theQueryNeedsItsOwnScopeTheTokenTenantAndTheCustomerTheCallerActsFor() throws Exception {
        String satish = "{\"customerId\":\"C-1001\",\"accountIds\":[\"" + EVERYDAY + "\"]}";
        mvc.perform(query(satish).with(bff("SCOPE_svc:payments.read"))).andExpect(status().isForbidden());
        mvc.perform(query(satish).with(bff(SCOPE)).header("X-Tenant-Id", "bank-b")).andExpect(status().isForbidden());
        mvc.perform(query(satish).with(bffFor(SCOPE, "C-1002")))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CUSTOMER_MISMATCH"));
        verify(core, never()).balance(anyString(), anyString());
    }

    @Test
    void theBodyCustomerIsAlwaysBoundToTheCallerAndNoCustomerContextFailsClosed() throws Exception {
        String satish = "{\"customerId\":\"C-1001\",\"accountIds\":[\"" + EVERYDAY + "\"]}";
        // No X-Customer-Id: the scope alone may not name any customer.
        mvc.perform(query(satish).with(service(SCOPE)))
                .andExpect(status().isForbidden()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("CUSTOMER_MISSING"));
        // X-Customer-Id without svc:on-behalf is ignored, so it does not supply a customer either.
        mvc.perform(query(satish).with(jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(new SimpleGrantedAuthority(SCOPE)))
                        .header("X-Customer-Id", "C-1001"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CUSTOMER_MISSING"));
        // Acting for Rohan, asking for Satish.
        mvc.perform(query(satish).with(bffFor(SCOPE, "C-1002")))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CUSTOMER_MISMATCH"));
        verify(core, never()).balance(anyString(), anyString());
    }

    @Test
    void aSlowCoreRead503sAtTheQueryDeadlineWithoutNamingTheSlowAccount() throws Exception {
        when(core.balance("bank-a", EVERYDAY)).thenReturn(Optional.of(core(EVERYDAY, "C-1001", "EVERYDAY", 500000, 480000)));
        when(core.balance("bank-a", SAVINGS)).thenAnswer(inv -> {
            Thread.sleep(5_000);
            return Optional.of(core(SAVINGS, "C-1001", "SAVINGS", 1000000, 1000000));
        });
        long start = System.nanoTime();
        String reply = mvc.perform(query("{\"customerId\":\"C-1001\",\"accountIds\":[\"" + EVERYDAY + "\",\"" + SAVINGS + "\"]}")
                        .with(bff(SCOPE)))
                .andExpect(status().isServiceUnavailable()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("CORE_UNAVAILABLE"))
                .andExpect(jsonPath("$.data").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
        assertThat(reply).doesNotContain(SAVINGS).doesNotContain(EVERYDAY);
    }
}
