package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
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

import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.CoreHolds;
import com.horus.bap.payments.application.port.out.CustomerStepUp;
import com.horus.bap.payments.application.port.out.CustomerStepUp.Consumed;
import com.horus.bap.payments.application.port.out.CustomerStepUp.Refused;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.domain.model.AccountFacts;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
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
    @MockitoBean CoreAccounts core;
    @MockitoSpyBean OrderV2Store store;

    @BeforeEach
    void clean() {
        jdbc.sql("TRUNCATE pay_order, pay_idempotency, pay_outbox, pay_hub_inbox, pay_step_up_use").update();
        reset(iam, store);
        when(core.facts("bank-a", "100-300001-1")).thenReturn(Optional.of(
                new AccountFacts("100-300001-1", "C-1002", "SAVINGS", "SGD", "ACTIVE", List.of())));
    }

    static RequestPostProcessor service() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.write"),
                new SimpleGrantedAuthority("SCOPE_svc:payments.read"));
    }

    /** Satish (C-1001) pays S$1,000.00 from his savings account to Rohan's account at this bank. */
    static String transferToRohan(String paymentId, String e2e) {
        return transferToRohan(paymentId, e2e, 100000);
    }

    static String transferToRohan(String paymentId, String e2e, long amountMinor) {
        return """
                {"paymentId":"%s","paymentType":"INTERNAL_TRANSFER","partyId":"C-1001",
                 "debtorAccount":{"accountId":"100-200001-1","name":"Satish Kumar"},
                 "amount":{"currency":"SGD","amountMinor":%d},
                 "creditor":{"kind":"ACCOUNT","accountNumber":"100-300001-1"},
                 "remittance":{"unstructured":"Rent December"},
                 "uetr":"7c9e6679-7425-40de-944b-e07fc1f90ae7","endToEndId":"%s"}""".formatted(paymentId, amountMinor, e2e);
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
        validated(paymentId, e2e, 100000);
        call(paymentId, ":request-authorisation", "r-" + paymentId, "{}").andExpect(jsonPath("$.status").value("PENDING_AUTH"));
    }

    private void validated(String paymentId, String e2e, long amountMinor) throws Exception {
        mvc.perform(post("/api/v2/payment-orders").with(service()).header("Idempotency-Key", "c-" + paymentId)
                .contentType(MediaType.APPLICATION_JSON).content(transferToRohan(paymentId, e2e, amountMinor)))
                .andExpect(status().isCreated());
        call(paymentId, ":validate", "v-" + paymentId, "{}").andExpect(jsonPath("$.status").value("VALIDATED"));
    }

    private ResultActions authorise(String paymentId, String key) throws Exception {
        return call(paymentId, ":authorise", key, "{\"limitReservationId\":\"lim_01JD0000000000000000000A01\"}");
    }

    private int stepUpUses() {
        return jdbc.sql("SELECT count(*) FROM pay_step_up_use").query(Integer.class).single();
    }

    /** Runs every call at once from its own thread and answers the HTTP status of each. */
    private List<Integer> inParallel(List<java.util.concurrent.Callable<Integer>> calls) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService threads = Executors.newFixedThreadPool(calls.size());
        try {
            List<Future<Integer>> runs = new ArrayList<>();
            for (var c : calls) {
                runs.add(threads.submit(() -> {
                    start.await(30, TimeUnit.SECONDS);
                    return c.call();
                }));
            }
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> f : runs) {
                statuses.add(f.get(60, TimeUnit.SECONDS));
            }
            return statuses;
        } finally {
            threads.shutdownNow();
        }
    }

    /** iam answers only once every caller has reached it, so all of them passed the PENDING_AUTH pre-check first. */
    private void iamAnswersTogether(int callers, Consumed answer) throws Exception {
        CyclicBarrier together = new CyclicBarrier(callers);
        when(iam.consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap())).thenAnswer(inv -> {
            together.await(30, TimeUnit.SECONDS);
            return answer;
        });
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

    /**
     * AT-09, domestic: a payment order has no amend operation, so its amount is the one stored at creation, and payments hands that
     * amount to iam as the binding of the sign. A token signed for S$1,000.00 (order A) is refused for an order of S$3,100.00
     * (order B): iam is replaced by a fake that, like the real one, accepts a token only for the amount it was signed for.
     */
    @Test
    void aTokenSignedForOneAmountIsRefusedForAnOrderOfAnotherAmount() throws Exception {
        long signedForMinor = 100000;
        long orderBMinor = 310000;
        validated(S2, "E2E-S2", orderBMinor);
        call(S2, ":request-authorisation", "r-" + S2, "{}").andExpect(jsonPath("$.status").value("PENDING_AUTH"));
        when(iam.consume(anyString(), anyString(), anyString(), eq(TOKEN), anyString(), anyMap())).thenAnswer(inv -> {
            Map<String, String> binding = inv.getArgument(5);
            return Long.toString(signedForMinor).equals(binding.get("amountMinor")) ? CONSUMED : new Refused("STEP_UP_INVALID");
        });

        sign(S2, "s-b").andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("STEP_UP_INVALID"));

        ArgumentCaptor<Map<String, String>> binding = ArgumentCaptor.captor();
        verify(iam).consume(anyString(), anyString(), anyString(), eq(TOKEN), eq("PAYMENT_ORDER_SIGN"), binding.capture());
        assertThat(binding.getValue()).containsEntry("amountMinor", Long.toString(orderBMinor));
        assertThat(orderStatus(S2)).isEqualTo("PENDING_AUTH");
        assertThat(signedEvents()).isZero();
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
        int auditedBefore = spentUnsigned(S2).size();
        // Even if iam answered the same reference twice (a same-key replay of its consume), the second order is not signed.
        when(iam.consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap())).thenReturn(CONSUMED);

        sign(S1, "s-1").andExpect(status().isOk());
        sign(S2, "s-2").andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("STEP_UP_INVALID"));

        assertThat(orderStatus(S2)).isEqualTo("PENDING_AUTH");
        assertThat(signedEvents()).isEqualTo(1);
        // The step-up of S2 was spent at iam and signed nothing: operations can see it (#381 N1).
        assertThat(spentUnsigned(S2)).hasSize(auditedBefore + 1).last().isEqualTo("authorisationRef=" + REF + "; ProblemException");
    }

    private List<String> spentUnsigned(String paymentId) {
        return jdbc.sql("SELECT reason FROM pay_control_audit WHERE tenant_id = 'bank-a' AND control_kind = 'STEP_UP_SPENT_UNSIGNED' "
                + "AND subject_id = ? AND action = 'step-up spent, order not signed' ORDER BY occurred_at, audit_id").param(paymentId).query(String.class).list();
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

    // ---- #381 S4: concurrency and partial failure --------------------------------------------------------------------

    @Test
    void sixSignsOfOneOrderWithTheSameTokenAtOnceSignItExactlyOnce() throws Exception {
        pendingAuth(S1, "E2E-S1");
        // Worst case for payments: iam answers every caller with the same reference (as on a same-key replay).
        int n = 6;
        iamAnswersTogether(n, CONSUMED);

        List<java.util.concurrent.Callable<Integer>> calls = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String key = "race-" + i;
            calls.add(() -> sign(S1, key).andReturn().getResponse().getStatus());
        }
        List<Integer> statuses = inParallel(calls);

        assertThat(statuses).filteredOn(st -> st == 200).hasSize(1);
        assertThat(statuses).filteredOn(st -> st != 200).allMatch(st -> st == 409 || st == 422);
        assertThat(stepUpUses()).isEqualTo(1);
        assertThat(signedEvents()).isEqualTo(1);
        assertThat(orderStatus(S1)).isEqualTo("VALIDATED");
    }

    @Test
    void oneTokenSentForTwoOrdersAtOnceSignsOneAndRefusesTheOther() throws Exception {
        pendingAuth(S1, "E2E-S1");
        pendingAuth(S2, "E2E-S2");
        iamAnswersTogether(2, CONSUMED);

        List<Integer> statuses = inParallel(List.of(
                () -> sign(S1, "pair-1").andReturn().getResponse().getStatus(),
                () -> sign(S2, "pair-2").andReturn().getResponse().getStatus()));

        assertThat(statuses).containsExactlyInAnyOrder(200, 422);
        assertThat(stepUpUses()).isEqualTo(1);
        assertThat(signedEvents()).isEqualTo(1);
        assertThat(List.of(orderStatus(S1), orderStatus(S2))).containsExactlyInAnyOrder("VALIDATED", "PENDING_AUTH");
    }

    @Test
    void aFailureAfterIamConsumedSignsNothingAndTheSameKeyRetrySignsOnce() throws Exception {
        pendingAuth(S1, "E2E-S1");
        int auditedBefore = spentUnsigned(S1).size();
        when(iam.consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap())).thenReturn(CONSUMED);
        // The database goes away after the step-up row is written and before the order is saved: all of it rolls back.
        doThrow(new TransientDataAccessResourceException("connection lost")).doCallRealMethod().when(store)
                .update(org.mockito.ArgumentMatchers.<PaymentOrderV2>any());

        mvc.perform(post("/api/v2/payment-orders/" + S1 + ":sign").with(service()).header("Idempotency-Key", "s-1")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\"" + TOKEN + "\"}"))
                .andExpect(status().is5xxServerError());
        assertThat(orderStatus(S1)).isEqualTo("PENDING_AUTH");
        assertThat(stepUpUses()).isZero();
        assertThat(signedEvents()).isZero();
        assertThat(spentUnsigned(S1)).hasSize(auditedBefore + 1).last()
                .isEqualTo("authorisationRef=" + REF + "; TransientDataAccessResourceException");

        // The token is spent at iam; the same key sends the same consumeKey, iam replays the reference, and the order is signed.
        sign(S1, "s-1").andExpect(status().isOk()).andExpect(jsonPath("$.authorisation.authorisationRef").value(REF));

        ArgumentCaptor<String> consumeKeys = ArgumentCaptor.forClass(String.class);
        verify(iam, times(2)).consume(anyString(), anyString(), consumeKeys.capture(), anyString(), anyString(), anyMap());
        assertThat(consumeKeys.getAllValues().get(1)).isEqualTo(consumeKeys.getAllValues().get(0));
        assertThat(stepUpUses()).isEqualTo(1);
        assertThat(signedEvents()).isEqualTo(1);
    }

    // ---- #381 S2: payments refuses to authorise a large unsigned order -----------------------------------------------

    private int authorisedEvents() {
        return jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.order.authorised.v3'").query(Integer.class).single();
    }

    @Test
    void anUnsignedSgd5000TransferIsNotAuthorisedEvenWhenAuthorisationWasNeverRequested() throws Exception {
        // INTERNAL_TRANSFER signature-required-from is S$5,000.00 (pay-step-up SU-INTERNAL-HIGH-AMOUNT).
        validated(S1, "E2E-S1", 500000);

        authorise(S1, "a-1").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONTROL_OUTCOME_MISSING"))
                .andExpect(jsonPath("$.violations[0].field").value("STEP_UP"));

        assertThat(orderStatus(S1)).isEqualTo("VALIDATED");
        assertThat(authorisedEvents()).isZero();
    }

    @Test
    void aSignedSgd5000TransferIsAuthorised() throws Exception {
        validated(S1, "E2E-S1", 500000);
        call(S1, ":request-authorisation", "r-" + S1, "{}").andExpect(jsonPath("$.status").value("PENDING_AUTH"));
        when(iam.consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap())).thenReturn(CONSUMED);
        sign(S1, "s-1").andExpect(status().isOk());

        authorise(S1, "a-1").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("AUTHORISED"));
        assertThat(authorisedEvents()).isEqualTo(1);
    }

    @Test
    void anUnsignedTransferOfOneCentToAnotherCustomersAccountIsNotAuthorised() throws Exception {
        validated(S1, "E2E-S1", 1);

        authorise(S1, "a-1").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONTROL_OUTCOME_MISSING"));
        assertThat(orderStatus(S1)).isEqualTo("VALIDATED");
        assertThat(authorisedEvents()).isZero();
    }
}
