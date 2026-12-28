package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.CoreAccounts.CoreUnavailable;
import com.horus.bap.payments.application.port.out.CoreHolds;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.PaymentHub.ProxyFound;
import com.horus.bap.payments.application.port.out.PaymentHub.ProxyThrottled;
import com.horus.bap.payments.domain.model.AccountHolder;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The name checks of the payments app (#370, #371). Satish Kumar (C-1001) checks Rohan Nair's Harbour Bank account
 * 100-300001-5 and Tan Wei Ming's PayNow mobile. A hub that is slow or down stores no lookup, creates no payment and holds no money.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false",
        "payments.proxy-lookup.rate-limit.max-lookups=3"})
@AutoConfigureMockMvc
class NameCheckApiTest {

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
    static final String ROHAN = "100-300001-5";
    static final String MOBILE = "+6591234567";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @MockitoBean PaymentHub hub;
    @MockitoBean CoreHolds holds;
    @MockitoBean CoreAccounts core;

    @BeforeEach
    void clean() {
        jdbc.sql("TRUNCATE pay_order, pay_idempotency, pay_outbox, pay_hub_inbox, pay_proxy_lookup, pay_proxy_lookup_budget, pay_own_bank_name_check").update();
        reset(hub, holds, core);
    }

    /** customer-bff's service token acting for {@code customer}. */
    static RequestPostProcessor bffFor(String customer) {
        RequestPostProcessor token = jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payments.read"), new SimpleGrantedAuthority("SCOPE_svc:payments.write"),
                new SimpleGrantedAuthority("SCOPE_svc:on-behalf"));
        return request -> {
            request.addHeader("X-Customer-Id", customer);
            return token.postProcessRequest(request);
        };
    }

    private ResultActions resolve(String key) throws Exception {
        return mvc.perform(post("/api/v1/proxy-lookups").with(bffFor("C-1001")).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"partyId\":\"C-1001\",\"method\":\"PAYNOW_MOBILE\",\"value\":\"%s\"}".formatted(MOBILE)));
    }

    private ResultActions holderName(String accountId) throws Exception {
        return mvc.perform(get("/api/v1/accounts/" + accountId + "/holder-name").with(bffFor("C-1001")));
    }

    private void nothingWasStoredOrHeld() {
        assertThat(jdbc.sql("SELECT count(*) FROM pay_proxy_lookup").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM pay_order").query(Long.class).single()).isZero();
        verifyNoInteractions(holds);
    }

    // ---- #371: hub failures --------------------------------------------------------------------------------------------

    @Test
    void aHubThatIsSlowAnswers504HubTimeoutAndStoresNothingThenTheSameKeyWorksOnceTheHubRecovers() throws Exception {
        doThrow(new PaymentHub.HubTimeout("no answer", null)).when(hub).lookupProxy("bank-a", "MOBILE", MOBILE);

        resolve("k-slow").andExpect(status().isGatewayTimeout()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("HUB_TIMEOUT"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("6591234567"))));
        nothingWasStoredOrHeld();

        reset(hub);
        when(hub.lookupProxy("bank-a", "MOBILE", MOBILE)).thenReturn(new ProxyFound("HUB-PXL-1", "TAN W** M***", "DBSSSGSG",
                Instant.now().plus(10, ChronoUnit.MINUTES)));
        resolve("k-slow").andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.payeeNameMasked").value("TAN W** M***"));
    }

    @Test
    void aHubThatIsDownAnswers503HubUnavailableAndStoresNothing() throws Exception {
        doThrow(new PaymentHub.HubDown("refused", null)).when(hub).lookupProxy("bank-a", "MOBILE", MOBILE);

        resolve("k-down").andExpect(status().isServiceUnavailable()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("HUB_UNAVAILABLE"));
        nothingWasStoredOrHeld();
    }

    @Test
    void theHubsOwnLookupLimitIsPassedOnAsTheSameRateLimitCodeWithRetryAfter() throws Exception {
        when(hub.lookupProxy("bank-a", "MOBILE", MOBILE)).thenReturn(new ProxyThrottled(30L));

        resolve("k-hub-limit").andExpect(status().isTooManyRequests()).andExpect(openApi().isValid(SPEC))
                .andExpect(header().string("Retry-After", "30"))
                .andExpect(jsonPath("$.code").value("PROXY_LOOKUP_RATE_LIMITED"));
        nothingWasStoredOrHeld();
    }

    @Test
    void aPartyIdStartingWithATildeIsRefusedBecauseThePrefixIsTheTenantCounters() throws Exception {
        mvc.perform(post("/api/v1/proxy-lookups").with(bffFor("C-1001")).header("Idempotency-Key", "k-tilde")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"partyId\":\"~tenant\",\"method\":\"PAYNOW_MOBILE\",\"value\":\"%s\"}".formatted(MOBILE)))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        nothingWasStoredOrHeld();
        verifyNoInteractions(hub);
    }

    // ---- #370: own-bank name -------------------------------------------------------------------------------------------

    private void core(String id, String status, String... restrictions) {
        when(core.holder("bank-a", id)).thenReturn(Optional.of(new AccountHolder(id, "Rohan Nair", status, List.of(restrictions))));
    }

    @Test
    void aPayableHarbourBankAccountShowsItsHoldersNameAndIsNotCached() throws Exception {
        core(ROHAN, "ACTIVE");

        holderName(ROHAN).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.accountId").value(ROHAN))
                .andExpect(jsonPath("$.holderName").value("Rohan N***"));
    }

    @Test
    void anUnknownAndAClosedAccountGetOneIdenticalRefusalWithoutAName() throws Exception {
        when(core.holder("bank-a", "100-999999-9")).thenReturn(Optional.empty());
        core("100-300009-0", "CLOSED");

        String unknown = holderName("100-999999-9").andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("ACCOUNT_NAME_UNAVAILABLE")).andReturn().getResponse().getContentAsString();
        String closed = holderName("100-300009-0").andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                .andReturn().getResponse().getContentAsString();

        assertThat(closed.replaceAll("\"(correlationId|instance)\":\"[^\"]*\"", "")).isEqualTo(
                unknown.replaceAll("\"(correlationId|instance)\":\"[^\"]*\"", ""));
        assertThat(closed).doesNotContain("Rohan").doesNotContain("CLOSED");
    }

    @Test
    void theNameReadSharesTheLookupBudgetOfTheParty() throws Exception {
        core(ROHAN, "ACTIVE");
        for (int i = 0; i < 3; i++) {
            holderName(ROHAN).andExpect(status().isOk());
        }
        holderName(ROHAN).andExpect(status().isTooManyRequests()).andExpect(openApi().isValid(SPEC))
                .andExpect(header().exists("Retry-After")).andExpect(jsonPath("$.code").value("PROXY_LOOKUP_RATE_LIMITED"));
    }

    @Test
    void aCoreThatDoesNotAnswerIs503CoreUnavailableAndNotARefusal() throws Exception {
        when(core.holder(anyString(), anyString())).thenThrow(new CoreUnavailable("core-acl did not answer", null));
        holderName(ROHAN).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("CORE_UNAVAILABLE"));
    }

    @Test
    void theReadNeedsACustomerAndThePaymentsReadScope() throws Exception {
        mvc.perform(get("/api/v1/accounts/" + ROHAN + "/holder-name")
                .with(jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.read"),
                        new SimpleGrantedAuthority("SCOPE_svc:on-behalf"))))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/accounts/" + ROHAN + "/holder-name")
                .with(jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.write"))))
                .andExpect(status().isForbidden());
        verifyNoInteractions(core);
    }

    // ---- #744: the full name for the payment service ----------------------------------------------------------------------

    private ResultActions registeredName(RequestPostProcessor caller, String accountId, String query) throws Exception {
        return mvc.perform(get("/api/v1/accounts/" + accountId + "/registered-name" + query).with(caller));
    }

    @Test
    void theFullNameOfTheCheckIsOnlyForTheSameCustomerWhileItCounts() throws Exception {
        Instant since = Instant.now().minusMillis(5);
        core(ROHAN, "ACTIVE");
        holderName(ROHAN).andExpect(status().isOk());

        registeredName(bffFor("C-1001"), ROHAN, "").andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.registeredName").value("Rohan Nair"));
        registeredName(bffFor("C-2002"), ROHAN, "").andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("NAME_CHECK_REQUIRED"));
        registeredName(bffFor("C-2002"), ROHAN, "?knownAs=SAVED_PAYEE").andExpect(status().isOk());

        // Every read is on the trail with its customer and how it was asked, never with the name.
        assertThat(jdbc.sql("SELECT party_id || '/' || coalesce(known_as, '-') || '/' || found FROM pay_registered_name_read_audit WHERE kind = 'OWN_BANK_NAME' AND lookup_id = :a AND at >= :since")
                .param("a", ROHAN).param("since", java.sql.Timestamp.from(since)).query(String.class).list())
                .containsExactlyInAnyOrder("C-1001/-/true", "C-2002/-/false", "C-2002/SAVED_PAYEE/true");

        jdbc.sql("UPDATE pay_own_bank_name_check SET tenant_id = 'bank-b'").update();
        registeredName(bffFor("C-1001"), ROHAN, "").andExpect(status().isUnprocessableEntity());
        jdbc.sql("UPDATE pay_own_bank_name_check SET tenant_id = 'bank-a', checked_at = now() - interval '2 hours', expires_at = now() - interval '1 hour'").update();
        registeredName(bffFor("C-1001"), ROHAN, "").andExpect(status().isUnprocessableEntity());
    }

    @Test
    void aCustomerTokenCannotReadTheFullName() throws Exception {
        RequestPostProcessor customer = jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1001"))
                .authorities(new SimpleGrantedAuthority("SCOPE_payments:read"), new SimpleGrantedAuthority("SCOPE_payments:write"));
        registeredName(customer, ROHAN, "").andExpect(status().isForbidden());
        verifyNoInteractions(core);
    }
}
