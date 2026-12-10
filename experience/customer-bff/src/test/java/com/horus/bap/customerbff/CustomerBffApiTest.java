package com.horus.bap.customerbff;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.session.SessionStore;
import com.horus.bap.customerbff.application.port.out.AccountBalances;
import com.horus.bap.customerbff.application.port.out.AccountBalances.Balance;
import com.horus.bap.customerbff.application.port.out.AccountsUnavailableException;
import com.horus.bap.customerbff.application.port.out.CustomerAccounts;
import com.horus.bap.customerbff.application.port.out.IdentityProvider;
import com.horus.bap.customerbff.application.port.out.IdentityProvider.InvalidCredentialsException;
import com.horus.bap.customerbff.application.port.out.IdentityProvider.Tokens;
import com.horus.bap.customerbff.application.port.out.SessionPort;
import com.horus.bap.customerbff.domain.model.SignedInCustomer;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * Sign-in with the session cookie, and Satish's accounts, against the OpenAPI contract. Keycloak, Redis, the customer service
 * and payments are faked; the account list comes from the relationships and the balances from payments (D-098).
 */
@SpringBootTest(properties = {"customer-bff.keycloak.client-secret=test"})
@AutoConfigureMockMvc
class CustomerBffApiTest {

    static final String SPEC = "api/openapi.yaml";

    @Autowired MockMvc mvc;
    @MockitoBean IdentityProvider identity;
    @MockitoBean SessionPort sessions;
    @MockitoBean CustomerAccounts customers;
    @MockitoBean AccountBalances balances;
    @MockitoBean SessionStore store;
    @MockitoBean JwtDecoder decoder;

    static RequestPostProcessor satish() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1001").claim("name", "Satish Kumar"))
                .authorities(new SimpleGrantedAuthority("SCOPE_accounts:read"));
    }

    static final String EVERYDAY = "100-200001-1";
    static final String SAVINGS = "100-200002-9";

    static Balance core(String id, String product, long balance, long available) {
        return new Balance(id, product, Money.ofMinor("SGD", balance), Money.ofMinor("SGD", available));
    }

    @Test
    void signingInSetsAnHttpOnlySessionCookieAndAnswers201() throws Exception {
        when(identity.authenticate("satish", "Satish-demo-1")).thenReturn(new Tokens("access", "refresh", Instant.now().plusSeconds(900),
                new SignedInCustomer("bank-a", "C-1001", "Satish Kumar")));
        when(sessions.open(any())).thenReturn("sid-123");
        mvc.perform(post("/v1/sessions").contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"satish\",\"password\":\"Satish-demo-1\"}"))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.displayName").value("Satish Kumar"))
                .andExpect(header().string("Set-Cookie", org.hamcrest.Matchers.allOf(org.hamcrest.Matchers.containsString("hb_session=sid-123"),
                        org.hamcrest.Matchers.containsString("HttpOnly"), org.hamcrest.Matchers.containsString("SameSite=Lax"))));
    }

    @Test
    void aWrongPasswordIs401WithNoCookie() throws Exception {
        when(identity.authenticate("satish", "wrong")).thenThrow(new InvalidCredentialsException());
        mvc.perform(post("/v1/sessions").contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"satish\",\"password\":\"wrong\"}"))
                .andExpect(status().isUnauthorized()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"))
                .andExpect(header().doesNotExist("Set-Cookie"));
    }

    @Test
    void signingOutExpiresTheCookie() throws Exception {
        mvc.perform(delete("/v1/sessions/current").cookie(new jakarta.servlet.http.Cookie("hb_session", "sid-123")).with(satish()))
                .andExpect(status().isNoContent()).andExpect(header().string("Set-Cookie", org.hamcrest.Matchers.containsString("Max-Age=0")));
    }

    @Test
    void satishSeesHisAccountsAndHome() throws Exception {
        when(customers.accountIdsOf("bank-a", "C-1001")).thenReturn(List.of(EVERYDAY, SAVINGS));
        when(balances.maxPerCall()).thenReturn(50);
        when(balances.balancesOf("bank-a", "C-1001", List.of(EVERYDAY, SAVINGS)))
                .thenReturn(List.of(core(EVERYDAY, "EVERYDAY", 500000, 480000), core(SAVINGS, "SAVINGS", 1000000, 1000000)));
        mvc.perform(get("/v1/accounts").with(satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data[0].accountId").value(EVERYDAY))
                .andExpect(jsonPath("$.data[0].name").value("Everyday")).andExpect(jsonPath("$.data[0].maskedNumber").value("0001"))
                .andExpect(jsonPath("$.data[0].balance.amountMinor").value(500000))
                .andExpect(jsonPath("$.data[0].availableBalance.amountMinor").value(480000))
                .andExpect(jsonPath("$.data[1].name").value("Savings")).andExpect(jsonPath("$.data[1].maskedNumber").value("0002"));
        mvc.perform(get("/v1/home").with(satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.displayName").value("Satish Kumar"));
    }

    @Test
    void noTokenIs401AndAMissingScopeIs403() throws Exception {
        mvc.perform(get("/v1/accounts")).andExpect(status().isUnauthorized());
        mvc.perform(get("/v1/accounts").with(jwt().jwt(j -> j.claim("tenant_id", "bank-a")))).andExpect(status().isForbidden());
    }

    @Test
    void theAccountsOfTheTokenCustomerAreAskedForInChunksOfThePaymentsCap() throws Exception {
        when(customers.accountIdsOf("bank-a", "C-1001")).thenReturn(List.of(EVERYDAY, SAVINGS, "100-200003-7"));
        when(balances.maxPerCall()).thenReturn(2);
        when(balances.balancesOf(eq("bank-a"), eq("C-1001"), any())).thenReturn(List.of());
        mvc.perform(get("/v1/accounts").with(satish())).andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(0));
        verify(balances).balancesOf("bank-a", "C-1001", List.of(EVERYDAY, SAVINGS));
        verify(balances).balancesOf("bank-a", "C-1001", List.of("100-200003-7"));
    }

    @Test
    void aCoreOutageBehindPaymentsIs503CoreUnavailable() throws Exception {
        when(customers.accountIdsOf(anyString(), anyString())).thenReturn(List.of(EVERYDAY));
        when(balances.maxPerCall()).thenReturn(50);
        when(balances.balancesOf(any(), any(), any())).thenThrow(new AccountsUnavailableException("down", new RuntimeException()));
        mvc.perform(get("/v1/accounts").with(satish())).andExpect(status().isServiceUnavailable()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("CORE_UNAVAILABLE"));
    }
}
