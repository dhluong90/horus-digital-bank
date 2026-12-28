package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.CoreHolds;
import com.horus.bap.payments.application.port.out.CustomerStepUp;
import com.horus.bap.payments.application.port.out.CustomerStepUp.Consumed;
import com.horus.bap.payments.application.port.out.PayeeRegistry;
import com.horus.bap.payments.application.port.out.PayeeRegistry.PayeeRecord;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.domain.model.AccountFacts;
import java.time.Instant;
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
 * #294: the first payment to a payee needs the customer's step-up, keyed by the payee and not by the account number; later payments
 * to the same payee do not. The payee comes from the customer record; the client's {@code payeeId} is only a claim.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false"})
@AutoConfigureMockMvc
class FirstPaymentToPayeeApiTest {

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
    static final String PAYEE = "pye_01JD0000000000000000000001";
    static final String TOKEN = "sut_firstpaymentfirstpaymentfirstpayment0000";
    static final Consumed CONSUMED = new Consumed("sup_01JZ0000000000000000000FP1", "PASSKEY", Instant.parse("2026-12-12T01:00:00Z"));

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @MockitoBean CustomerStepUp iam;
    @MockitoBean PayeeRegistry payees;
    @MockitoBean PaymentHub hub;
    @MockitoBean CoreHolds holds;
    @MockitoBean CoreAccounts core;

    @BeforeEach
    void clean() {
        jdbc.sql("TRUNCATE pay_order, pay_idempotency, pay_outbox, pay_hub_inbox, pay_step_up_use").update();
        reset(iam, payees, core);
    }

    static RequestPostProcessor service() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.write"),
                new SimpleGrantedAuthority("SCOPE_svc:payments.read"));
    }

    /** Satish pays S$50 (below every amount floor) to Rohan's account at this bank, naming the saved payee when {@code payeeId} is given. */
    private void validated(String paymentId, String payeeId, String creditorAccount) throws Exception {
        String payee = payeeId == null ? "" : "\"payeeId\":\"" + payeeId + "\",";
        mvc.perform(post("/api/v2/payment-orders").with(service()).header("Idempotency-Key", "c-" + paymentId).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"paymentId":"%s","paymentType":"INTERNAL_TRANSFER","partyId":"C-1001",%s
                                 "debtorAccount":{"accountId":"100-200001-1","name":"Satish Kumar"},
                                 "amount":{"currency":"SGD","amountMinor":5000},
                                 "creditor":{"kind":"ACCOUNT","accountNumber":"%s"},
                                 "uetr":"7c9e6679-7425-40de-944b-e07fc1f90ae7","endToEndId":"E2E-%s"}""".formatted(paymentId, payee, creditorAccount, paymentId)))
                .andExpect(status().isCreated());
        call(paymentId, ":validate", "v-" + paymentId, "{}").andExpect(jsonPath("$.status").value("VALIDATED"));
    }

    private ResultActions call(String paymentId, String op, String key, String body) throws Exception {
        var req = post("/api/v2/payment-orders/" + paymentId + op).with(service()).header("Idempotency-Key", key);
        if (body != null) {
            req = req.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(req);
    }

    private ResultActions authorise(String paymentId) throws Exception {
        return call(paymentId, ":authorise", "a-" + paymentId, "{\"limitReservationId\":\"lim_01JD0000000000000000000A01\"}");
    }

    private static PayeeRecord rohan(boolean newPayee) {
        return new PayeeRecord(PAYEE, "C-1001", "100-300001-1", null, null, null, newPayee);
    }

    private static final String P1 = "pmt_01JD0000000000000000000FP1";
    private static final String P2 = "pmt_01JD0000000000000000000FP2";
    private static final String P3 = "pmt_01JD0000000000000000000FP3";

    @Test
    void theFirstPaymentToANewPayeeIsRefusedUntilSignedThenTheNextOneNeedsNoStepUp() throws Exception {
        when(payees.find("bank-a", "C-1001", PAYEE)).thenReturn(Optional.of(rohan(true)));
        validated(P1, PAYEE, "100-300001-1");
        authorise(P1).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONTROL_OUTCOME_MISSING"));

        call(P1, ":request-authorisation", "r-" + P1, null).andExpect(jsonPath("$.status").value("PENDING_AUTH"));
        when(iam.consume(anyString(), eq("C-1001"), anyString(), eq(TOKEN), anyString(), anyMap())).thenReturn(CONSUMED);
        call(P1, ":sign", "s-" + P1, "{\"stepUpToken\":\"" + TOKEN + "\"}").andExpect(status().isOk());
        authorise(P1).andExpect(status().isOk());
        verify(payees, never()).recordFirstPayment(anyString(), anyString(), anyString(), anyString());
        // Once it is sent, customer is told the payee has been paid, with a key that is stable for this order.
        when(hub.submit(eq("bank-a"), any())).thenReturn(new PaymentHub.Unconfirmed("read timed out"));
        call(P1, ":submit-to-hub", "h-" + P1, null).andExpect(status().isOk());
        verify(payees).recordFirstPayment("bank-a", "C-1001", PAYEE, "first-payment:" + P1);

        // Customer now says the payee is established: the second payment goes through without a step-up.
        when(payees.find("bank-a", "C-1001", PAYEE)).thenReturn(Optional.of(rohan(false)));
        validated(P2, PAYEE, "100-300001-1");
        authorise(P2).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("AUTHORISED"));
    }

    @Test
    void anEstablishedPayeeIdClaimedForAnotherAccountIsStillAFirstPayment() throws Exception {
        // The id is Rohan's, established; the money goes to a different account number. Keyed by the payee record, the claim does not help.
        when(payees.find("bank-a", "C-1001", PAYEE)).thenReturn(Optional.of(rohan(false)));
        validated(P3, PAYEE, "100-999999-9");
        authorise(P3).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONTROL_OUTCOME_MISSING"));
        verify(payees, never()).recordFirstPayment(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void anUnknownPayeeOrAPayeeOfAnotherCustomerIsAFirstPayment() throws Exception {
        when(payees.find("bank-a", "C-1001", PAYEE)).thenReturn(Optional.empty());
        validated(P1, PAYEE, "100-300001-1");
        authorise(P1).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONTROL_OUTCOME_MISSING"));

        when(payees.find("bank-a", "C-1001", PAYEE))
                .thenReturn(Optional.of(new PayeeRecord(PAYEE, "C-1002", "100-300001-1", null, null, null, false)));
        validated(P2, PAYEE, "100-300001-1");
        authorise(P2).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONTROL_OUTCOME_MISSING"));
    }

    @Test
    void whenCustomerCannotBeAskedThePaymentIsTreatedAsAFirstPayment() throws Exception {
        when(payees.find(anyString(), anyString(), anyString())).thenThrow(new PayeeRegistry.Unavailable("customer down", null));
        validated(P1, PAYEE, "100-300001-1");
        authorise(P1).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONTROL_OUTCOME_MISSING"));
    }

    @Test
    void anOrderThatNamesNoSavedPayeeNeedsTheCustomersSignatureEachTime() throws Exception {
        validated(P1, null, "100-300001-1");
        authorise(P1).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONTROL_OUTCOME_MISSING"));

        call(P1, ":request-authorisation", "r-" + P1, null).andExpect(jsonPath("$.status").value("PENDING_AUTH"));
        when(iam.consume(anyString(), eq("C-1001"), anyString(), eq(TOKEN), anyString(), anyMap())).thenReturn(CONSUMED);
        call(P1, ":sign", "s-" + P1, "{\"stepUpToken\":\"" + TOKEN + "\"}").andExpect(status().isOk());
        authorise(P1).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("AUTHORISED"));

        // Paid once, but not saved: the next payment to the same account asks again.
        validated(P2, null, "100-300001-1");
        authorise(P2).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONTROL_OUTCOME_MISSING"));
        verify(payees, never()).recordFirstPayment(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void aTransferToTheCustomersOwnAccountNeedsNoSignature() throws Exception {
        accountBelongsTo("100-200002-1", "C-1001");
        accountBelongsTo("100-200001-1", "C-1001");
        validated(P1, null, "100-200002-1");
        authorise(P1).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("AUTHORISED"));
    }

    @Test
    void aTransferFromAnotherCustomersAccountToTheOwnAccountNeedsTheSignature() throws Exception {
        accountBelongsTo("100-200002-1", "C-1001");
        accountBelongsTo("100-200001-1", "C-1002");
        validated(P1, null, "100-200002-1");
        authorise(P1).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONTROL_OUTCOME_MISSING"));
    }

    private void accountBelongsTo(String account, String party) {
        when(core.facts("bank-a", account)).thenReturn(Optional.of(new AccountFacts(account, party, "SAVINGS", "SGD", "ACTIVE", List.of())));
    }

    @Test
    void whenTheCoreIsDownAnOwnAccountTransferWaitsForTheRepeatedCall() throws Exception {
        when(core.facts("bank-a", "100-200002-1")).thenThrow(new CoreAccounts.CoreUnavailable("core down", null));
        validated(P1, null, "100-200002-1");
        authorise(P1).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("CORE_UNAVAILABLE"));
    }
}
