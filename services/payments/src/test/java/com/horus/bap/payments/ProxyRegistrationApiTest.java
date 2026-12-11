package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.CustomerDirectory;
import com.horus.bap.payments.application.port.out.CustomerStepUp;
import com.horus.bap.payments.application.port.out.CustomerStepUp.Consumed;
import com.horus.bap.payments.application.port.out.CustomerStepUp.Refused;
import com.horus.bap.payments.application.port.out.PaymentHub.HubDown;
import com.horus.bap.payments.application.port.out.ProxyRegistry;
import com.horus.bap.payments.application.port.out.ProxyRegistry.RegisterRefused;
import com.horus.bap.payments.application.port.out.ProxyRegistry.Registered;
import com.horus.bap.payments.domain.model.AccountFacts;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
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
 * PayNow registration (#295) against a real PostgreSQL and the OpenAPI contract, with iam, the hub, the customer service and the
 * core replaced at their ports. Satish (C-1001) links his mobile +6591234567 to savings account 100-200001-1.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false"})
@AutoConfigureMockMvc
class ProxyRegistrationApiTest {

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
    static final String TOKEN = "sut_paynowregisterpaynowregisterpaynowregister";
    static final String REF = "sup_01JZ00000000000000000000R1";
    static final Consumed CONSUMED = new Consumed(REF, "PASSKEY", Instant.parse("2026-12-11T09:00:00Z"));
    static final String BODY = """
            {"proxyType":"MOBILE","proxyValue":"+6591234567","accountId":"100-200001-1","stepUpToken":"%s"}""".formatted(TOKEN);

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @MockitoBean CustomerStepUp iam;
    @MockitoBean ProxyRegistry hub;
    @MockitoBean CustomerDirectory customers;
    @MockitoBean CoreAccounts core;

    @BeforeEach
    void clean() {
        jdbc.sql("TRUNCATE pay_proxy_registration, pay_idempotency, pay_outbox, pay_step_up_use").update();
        reset(iam, hub, customers, core);
        when(core.facts("bank-a", "100-200001-1")).thenReturn(Optional.of(
                new AccountFacts("100-200001-1", "C-1001", "SAVINGS", "SGD", "ACTIVE", List.of())));
        when(core.facts("bank-a", "100-300001-1")).thenReturn(Optional.of(
                new AccountFacts("100-300001-1", "C-1002", "EVERYDAY", "SGD", "ACTIVE", List.of())));
        when(customers.ownsProxy("bank-a", "C-1001", "MOBILE", "+6591234567")).thenReturn(true);
        when(customers.holderName("bank-a", "C-1001")).thenReturn("Satish Kumar");
        when(iam.consume(anyString(), anyString(), anyString(), eq(TOKEN), anyString(), anyMap())).thenReturn(CONSUMED);
        when(hub.register(anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(new Registered("reg-hub-1", "S***** K****", Instant.parse("2026-12-11T09:00:05Z")));
    }

    /** The BFF's service token acting for {@code customer} (svc:on-behalf, X-Customer-Id). */
    static RequestPostProcessor bffFor(String customer) {
        RequestPostProcessor token = jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payments.write"), new SimpleGrantedAuthority("SCOPE_svc:payments.read"),
                new SimpleGrantedAuthority("SCOPE_svc:on-behalf"));
        return request -> {
            if (customer != null) {
                request.addHeader("X-Customer-Id", customer);
            }
            return token.postProcessRequest(request);
        };
    }

    private ResultActions register(String customer, String key, String body) throws Exception {
        return mvc.perform(post("/api/v1/proxy-registrations").with(bffFor(customer)).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(openApi().isValid(SPEC));
    }

    private String registerOk(String key) throws Exception {
        String json = register("C-1001", key, BODY).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return com.jayway.jsonpath.JsonPath.read(json, "$.registrationId");
    }

    private int rows(String where) {
        return jdbc.sql("SELECT count(*) FROM pay_proxy_registration " + where).query(Integer.class).single();
    }

    @Test
    void satishLinksHisMobileToSavingsSpendingHisStepUpOnceAndStoringNoFullNumber() throws Exception {
        register("C-1001", "k-1", BODY).andExpect(status().isCreated())
                .andExpect(header().string("Location", org.hamcrest.Matchers.matchesPattern("/api/v1/proxy-registrations/ppr_[0-9A-Z]{26}")))
                .andExpect(jsonPath("$.proxyType").value("MOBILE")).andExpect(jsonPath("$.maskedProxy").value("****4567"))
                .andExpect(jsonPath("$.maskedName").value("S***** K****")).andExpect(jsonPath("$.accountId").value("100-200001-1"));

        ArgumentCaptor<Map<String, String>> binding = ArgumentCaptor.captor();
        verify(iam).consume(eq("bank-a"), eq("C-1001"), anyString(), eq(TOKEN), eq("PAYNOW_PROXY_REGISTER"), binding.capture());
        assertThat(binding.getValue()).containsEntry("proxyType", "MOBILE").containsEntry("proxyValue", "+6591234567")
                .containsEntry("accountId", "100-200001-1");
        verify(hub).register(eq("bank-a"), anyString(), eq("C-1001"), eq("100-200001-1"), eq("Satish Kumar"), eq("MOBILE"), eq("+6591234567"));
        assertThat(jdbc.sql("SELECT authorisation_ref FROM pay_step_up_use").query(String.class).single()).isEqualTo(REF);
        // Nothing at rest holds the full number, the step-up token or the hub's raw value.
        assertThat(jdbc.sql("SELECT string_agg(t::text, ' ') FROM pay_proxy_registration t").query(String.class).single())
                .doesNotContain("+6591234567").doesNotContain(TOKEN);
        // The audit event carries the authorisation reference and the masked proxy only.
        String event = jdbc.sql("SELECT payload::text FROM pay_outbox WHERE event_type = 'payments.proxy-registration.registered.v1'")
                .query(String.class).single();
        assertThat(event).contains(REF).contains("****4567").doesNotContain("+6591234567").doesNotContain(TOKEN);
    }

    @Test
    void aReplayWithTheSameKeyAnswersTheFirstResultAndCallsNeitherIamNorTheHubAgain() throws Exception {
        String id = registerOk("k-2");
        register("C-1001", "k-2", BODY).andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.registrationId").value(id));
        verify(iam, times(1)).consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap());
        verify(hub, times(1)).register(anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString());
        assertThat(rows("")).isEqualTo(1);
    }

    @Test
    void theSameKeyWithAnotherNumberIsRefused() throws Exception {
        registerOk("k-3");
        register("C-1001", "k-3", BODY.replace("+6591234567", "+6598887777")).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSE_MISMATCH"));
    }

    @Test
    void aProxyAlreadyLinkedAtThisBankIsRefusedWithADocumentedCodeAndNothingIsStored() throws Exception {
        when(hub.register(anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(new RegisterRefused("PROXY_ALREADY_REGISTERED"));
        register("C-1001", "k-4", BODY).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PROXY_ALREADY_REGISTERED"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("already linked")));
        assertThat(rows("")).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM pay_outbox").query(Integer.class).single()).isZero();
    }

    @Test
    void aProxyHeldAtAnotherBankIsRefusedWithItsOwnCode() throws Exception {
        when(hub.register(anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(new RegisterRefused("PROXY_REGISTERED_AT_OTHER_BANK"));
        register("C-1001", "k-5", BODY).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PROXY_REGISTERED_AT_OTHER_BANK"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("another bank")));
    }

    @Test
    void nricIsRegisteredWithItsMaskedForm() throws Exception {
        when(customers.ownsProxy("bank-a", "C-1001", "NRIC", "S1234567D")).thenReturn(true);
        register("C-1001", "k-6", """
                {"proxyType":"NRIC","proxyValue":"s1234567d","accountId":"100-200001-1","stepUpToken":"%s"}""".formatted(TOKEN))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.proxyType").value("NRIC"))
                .andExpect(jsonPath("$.maskedProxy").value("S****67D"));
    }

    @Test
    void aStepUpIamRefusesSpendsNothingAndNeverReachesTheHub() throws Exception {
        when(iam.consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap())).thenReturn(new Refused("STEP_UP_INVALID"));
        register("C-1001", "k-7", BODY).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("STEP_UP_INVALID"));
        verify(hub, never()).register(any(), any(), any(), any(), any(), any(), any());
        assertThat(rows("")).isZero();
    }

    @Test
    void iamDownFailsClosedAndTheSameKeyMayBeRepeated() throws Exception {
        when(iam.consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap()))
                .thenThrow(new CustomerStepUp.Unavailable("down", null));
        register("C-1001", "k-8", BODY).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("STEP_UP_UNAVAILABLE"));
        verify(hub, never()).register(any(), any(), any(), any(), any(), any(), any());
        org.mockito.Mockito.doReturn(CONSUMED).when(iam).consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap());
        register("C-1001", "k-8", BODY).andExpect(status().isCreated());
    }

    @Test
    void aSpentAuthorisationReferenceCannotRegisterASecondProxy() throws Exception {
        registerOk("k-9");
        when(customers.ownsProxy("bank-a", "C-1001", "MOBILE", "+6598887777")).thenReturn(true);
        register("C-1001", "k-9b", BODY.replace("+6591234567", "+6598887777")).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("STEP_UP_INVALID"));
        assertThat(rows("")).isEqualTo(1);
    }

    @Test
    void anotherCustomersAccountIsNotFoundAndTheStepUpIsNotSpent() throws Exception {
        register("C-1001", "k-10", BODY.replace("100-200001-1", "100-300001-1")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
        verify(iam, never()).consume(any(), any(), any(), any(), any(), any());
    }

    @Test
    void aNumberThatIsNotTheCustomersOwnIsRefusedBeforeAnyStepUp() throws Exception {
        register("C-1001", "k-11", BODY.replace("+6591234567", "+6598887777")).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("PROXY_NOT_OWNED"));
        verify(iam, never()).consume(any(), any(), any(), any(), any(), any());
        verify(hub, never()).register(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void uenAndBadFormatsAreRefused() throws Exception {
        // UEN is outside the contract's enum, so the request is sent without contract validation to prove the server refuses it too.
        mvc.perform(post("/api/v1/proxy-registrations").with(bffFor("C-1001")).header("Idempotency-Key", "k-12")
                .contentType(MediaType.APPLICATION_JSON).content(BODY.replace("MOBILE", "UEN"))).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("PROXY_TYPE_NOT_SUPPORTED"));
        register("C-1001", "k-13", BODY.replace("+6591234567", "91234567")).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void aCallerActingForNoCustomerIsRefused() throws Exception {
        register(null, "k-14", BODY).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CUSTOMER_MISSING"));
    }

    @Test
    void theListShowsOnlyMyActiveProxiesMasked() throws Exception {
        registerOk("k-15");
        mvc.perform(get("/api/v1/proxy-registrations").with(bffFor("C-1001"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.registrations.length()").value(1))
                .andExpect(jsonPath("$.registrations[0].maskedProxy").value("****4567"));
        mvc.perform(get("/api/v1/proxy-registrations").with(bffFor("C-1002"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.registrations.length()").value(0));
    }

    @Test
    void satishRemovesHisProxyAndASecondRemovalIsNotFound() throws Exception {
        String id = registerOk("k-16");
        mvc.perform(delete("/api/v1/proxy-registrations/" + id).with(bffFor("C-1001")).header("Idempotency-Key", "d-1"))
                .andExpect(status().isNoContent()).andExpect(openApi().isValid(SPEC));
        verify(hub).remove(eq("bank-a"), anyString(), eq("C-1001"), eq("reg-hub-1"));
        assertThat(rows("WHERE status = 'REMOVED'")).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.proxy-registration.removed.v1'")
                .query(Integer.class).single()).isEqualTo(1);
        // a replay of the same key answers the first result; a new key finds nothing left to remove
        mvc.perform(delete("/api/v1/proxy-registrations/" + id).with(bffFor("C-1001")).header("Idempotency-Key", "d-1"))
                .andExpect(status().isNoContent()).andExpect(header().string("Idempotency-Replayed", "true"));
        mvc.perform(delete("/api/v1/proxy-registrations/" + id).with(bffFor("C-1001")).header("Idempotency-Key", "d-2"))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("PROXY_REGISTRATION_NOT_FOUND"));
        verify(hub, times(1)).remove(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void anotherCustomerRemovingMyProxyGetsTheSame404AsAnUnknownId() throws Exception {
        String id = registerOk("k-17");
        String foreign = mvc.perform(delete("/api/v1/proxy-registrations/" + id).with(bffFor("C-1002")).header("Idempotency-Key", "d-3"))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC)).andReturn().getResponse().getContentAsString();
        String unknown = mvc.perform(delete("/api/v1/proxy-registrations/ppr_01JZ0000000000000000000000").with(bffFor("C-1002"))
                .header("Idempotency-Key", "d-4")).andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();
        assertThat(com.jayway.jsonpath.JsonPath.<String>read(foreign, "$.code"))
                .isEqualTo(com.jayway.jsonpath.JsonPath.<String>read(unknown, "$.code"));
        assertThat(com.jayway.jsonpath.JsonPath.<String>read(foreign, "$.detail"))
                .isEqualTo(com.jayway.jsonpath.JsonPath.<String>read(unknown, "$.detail"));
        verify(hub, never()).remove(any(), any(), any(), any());
        assertThat(rows("WHERE status = 'ACTIVE'")).isEqualTo(1);
    }

    @Test
    void aHubThatCannotBeReachedLeavesTheProxyActiveAndTheRemovalMayBeRepeated() throws Exception {
        String id = registerOk("k-18");
        org.mockito.Mockito.doThrow(new HubDown("down", null)).when(hub).remove(any(), any(), any(), any());
        mvc.perform(delete("/api/v1/proxy-registrations/" + id).with(bffFor("C-1001")).header("Idempotency-Key", "d-5"))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("HUB_UNAVAILABLE"));
        assertThat(rows("WHERE status = 'ACTIVE'")).isEqualTo(1);
        org.mockito.Mockito.doNothing().when(hub).remove(any(), any(), any(), any());
        mvc.perform(delete("/api/v1/proxy-registrations/" + id).with(bffFor("C-1001")).header("Idempotency-Key", "d-5"))
                .andExpect(status().isNoContent());
        assertThat(rows("WHERE status = 'REMOVED'")).isEqualTo(1);
    }
}
