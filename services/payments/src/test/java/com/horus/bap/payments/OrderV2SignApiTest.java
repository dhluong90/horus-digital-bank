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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.payments.application.port.out.CoreHolds;
import com.horus.bap.payments.application.port.out.CustomerStepUp;
import com.horus.bap.payments.application.port.out.CustomerStepUp.Consumed;
import com.horus.bap.payments.application.port.out.CustomerStepUp.Refused;
import com.horus.bap.payments.application.port.out.PaymentHub;
import java.time.Instant;
import java.util.Map;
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
 * Signing a Payment Order v2 with the customer's step-up (#381, ADR-0010), against a real PostgreSQL and the OpenAPI contract,
 * with iam replaced at its port. payments spends the token itself with the binding of the stored order, records only what iam
 * answers, fails closed when iam is down, and accepts one authorisation reference for one order.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false"})
@AutoConfigureMockMvc
class OrderV2SignApiTest {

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
    static final String S1 = "pmt_01JD00000000000000000000S1";
    static final String S2 = "pmt_01JD00000000000000000000S2";
    static final String TOKEN = "sut_paymentssignpaymentssignpaymentssignpayment";
    static final String REF = "sup_01JZ00000000000000000000S2";
    static final Instant VERIFIED_AT = Instant.parse("2026-12-11T09:00:00Z");
    static final Consumed CONSUMED = new Consumed(REF, "PASSKEY", VERIFIED_AT);

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @MockitoBean CustomerStepUp iam;
    @MockitoBean PaymentHub hub;
    @MockitoBean CoreHolds holds;

    @BeforeEach
    void clean() {
        jdbc.sql("TRUNCATE pay_order, pay_idempotency, pay_outbox, pay_hub_inbox, pay_step_up_use").update();
        reset(iam);
    }

    static RequestPostProcessor service() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.write"),
                new SimpleGrantedAuthority("SCOPE_svc:payments.read"));
    }

    /** Satish (C-1001) pays S$1,000.00 from his savings account to Rohan's account at this bank. */
    static String transferToRohan(String paymentId, String e2e) {
        return """
                {"paymentId":"%s","paymentType":"INTERNAL_TRANSFER","partyId":"C-1001",
                 "debtorAccount":{"accountId":"100-200001-1","name":"Satish Kumar"},
                 "amount":{"currency":"SGD","amountMinor":100000},
                 "creditor":{"kind":"ACCOUNT","accountNumber":"100-300001-1"},
                 "remittance":{"unstructured":"Rent December"},
                 "uetr":"7c9e6679-7425-40de-944b-e07fc1f90ae7","endToEndId":"%s"}""".formatted(paymentId, e2e);
    }

    /** The binding iam approved for S1: exactly the stored order's facts. */
    static Map<String, String> bindingOf(String paymentId) {
        return Map.of("paymentId", paymentId, "debtorAccountId", "100-200001-1", "creditorRef", "100-300001-1", "currency", "SGD",
                "amountMinor", "100000");
    }

    private ResultActions call(String paymentId, String op, String key, String body) throws Exception {
        var req = post("/api/v2/payment-orders/" + paymentId + op).with(service()).header("Idempotency-Key", key);
        if (body != null) {
            req = req.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(req).andExpect(openApi().isValid(SPEC));
    }

    private ResultActions sign(String paymentId, String key) throws Exception {
        return call(paymentId, ":sign", key, "{\"stepUpToken\":\"" + TOKEN + "\"}");
    }

    private void pendingAuth(String paymentId, String e2e) throws Exception {
        mvc.perform(post("/api/v2/payment-orders").with(service()).header("Idempotency-Key", "c-" + paymentId)
                .contentType(MediaType.APPLICATION_JSON).content(transferToRohan(paymentId, e2e))).andExpect(status().isCreated());
        call(paymentId, ":validate", "v-" + paymentId, "{}").andExpect(jsonPath("$.status").value("VALIDATED"));
        call(paymentId, ":request-authorisation", "r-" + paymentId, null).andExpect(jsonPath("$.status").value("PENDING_AUTH"));
    }

    private String orderStatus(String paymentId) {
        return jdbc.sql("SELECT status FROM pay_order WHERE tenant_id = 'bank-a' AND payment_id = ?").param(paymentId)
                .query(String.class).single();
    }

    private int signedEvents() {
        return jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.order.signed.v2'").query(Integer.class).single();
    }

    @Test
    void satishSignsSgd1000WithHisStepUpAndPaymentsRecordsWhatIamAnswered() throws Exception {
        pendingAuth(S1, "E2E-S1");
        when(iam.consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap())).thenReturn(CONSUMED);

        sign(S1, "s-1").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("VALIDATED"))
                .andExpect(jsonPath("$.authorisation.authorisationRef").value(REF))
                .andExpect(jsonPath("$.authorisation.authMethod").value("PASSKEY"))
                .andExpect(jsonPath("$.authorisation.signedAt").value("2026-12-11T09:00:00Z"));

        // The customer is the order's party and the facts are the stored order's, never the caller's.
        verify(iam).consume(eq("bank-a"), eq("C-1001"), anyString(), eq(TOKEN), eq("PAYMENT_ORDER_SIGN"), eq(bindingOf(S1)));
        assertThat(signedEvents()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT payment_id FROM pay_step_up_use WHERE tenant_id = 'bank-a' AND authorisation_ref = ?").param(REF)
                .query(String.class).single()).isEqualTo(S1);
    }

    @Test
    void aReplayWithTheSameKeyAnswersTheFirstResultAndDoesNotSpendAgain() throws Exception {
        pendingAuth(S1, "E2E-S1");
        when(iam.consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap())).thenReturn(CONSUMED);

        sign(S1, "s-1").andExpect(status().isOk());
        sign(S1, "s-1").andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.authorisation.authorisationRef").value(REF));

        verify(iam, times(1)).consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap());
        assertThat(signedEvents()).isEqualTo(1);
    }

    @Test
    void aSecondSignWithANewKeyIsRefusedBecauseTheOrderIsNoLongerPendingAuth() throws Exception {
        pendingAuth(S1, "E2E-S1");
        when(iam.consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap())).thenReturn(CONSUMED);
        sign(S1, "s-1").andExpect(status().isOk());

        sign(S1, "s-2").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PAYMENT_STATE_CONFLICT"));

        verify(iam, times(1)).consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap());
    }

    @Test
    void aStepUpForAnotherAmountOrAnExpiredTokenIsRefusedAndTheOrderStaysPendingAuth() throws Exception {
        pendingAuth(S1, "E2E-S1");
        // iam answers one code for a changed binding (S$100 approved, S$1,000 asked) and for an expired token alike.
        when(iam.consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap()))
                .thenReturn(new Refused("STEP_UP_INVALID"));

        sign(S1, "s-1").andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("STEP_UP_INVALID"));

        assertThat(orderStatus(S1)).isEqualTo("PENDING_AUTH");
        assertThat(signedEvents()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM pay_step_up_use").query(Integer.class).single()).isZero();
    }

    @Test
    void whenIamIsDownNothingIsSignedAndTheSameKeyWorksOnceIamIsBack() throws Exception {
        pendingAuth(S1, "E2E-S1");
        when(iam.consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap()))
                .thenThrow(new CustomerStepUp.Unavailable("iam answered 503", null));

        sign(S1, "s-1").andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("STEP_UP_UNAVAILABLE"));
        assertThat(orderStatus(S1)).isEqualTo("PENDING_AUTH");
        assertThat(signedEvents()).isZero();

        reset(iam);
        when(iam.consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap())).thenReturn(CONSUMED);
        sign(S1, "s-1").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("VALIDATED"));
    }

    @Test
    void oneAuthorisationReferenceSignsOneOrderOnly() throws Exception {
        pendingAuth(S1, "E2E-S1");
        pendingAuth(S2, "E2E-S2");
        // Even if iam answered the same reference twice (a same-key replay of its consume), the second order is not signed.
        when(iam.consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap())).thenReturn(CONSUMED);

        sign(S1, "s-1").andExpect(status().isOk());
        sign(S2, "s-2").andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("STEP_UP_INVALID"));

        assertThat(orderStatus(S2)).isEqualTo("PENDING_AUTH");
        assertThat(signedEvents()).isEqualTo(1);
    }

    @Test
    void anOrderThatIsNotPendingAuthIsRefusedWithoutSpendingTheToken() throws Exception {
        mvc.perform(post("/api/v2/payment-orders").with(service()).header("Idempotency-Key", "c-S1")
                .contentType(MediaType.APPLICATION_JSON).content(transferToRohan(S1, "E2E-S1"))).andExpect(status().isCreated());

        sign(S1, "s-1").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PAYMENT_STATE_CONFLICT"));

        verify(iam, never()).consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap());
    }

    @Test
    void theCallerCannotNameTheAuthorisationItself() throws Exception {
        pendingAuth(S1, "E2E-S1");

        mvc.perform(post("/api/v2/payment-orders/" + S1 + ":sign").with(service()).header("Idempotency-Key", "s-1")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"authorisationRef\":\"" + REF + "\",\"authMethod\":\"PASSKEY\"}"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        verify(iam, never()).consume(anyString(), anyString(), anyString(), anyString(), anyString(), any());
        assertThat(orderStatus(S1)).isEqualTo("PENDING_AUTH");
    }
}
