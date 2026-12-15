package com.horus.bap.paymentsbff;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.session.SessionStore;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Refused;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus.EarlierPayment;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus.State;
import java.time.Instant;
import java.util.Optional;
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
 * The repeat-payment warning (#303, screens 20 to 22) through the BFF, against the OpenAPI. Satish Kumar (C-1001, bank-a) sends
 * S$200.00 to Ben Lim a second time within minutes. payment-process is faked.
 */
@SpringBootTest(properties = {"spring.kafka.listener.auto-startup=false"})
@AutoConfigureMockMvc
class DuplicateAnswerBffApiTest {

    static final String SPEC = "api/openapi.yaml";
    static final String PMT = "pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA";
    static final String ANSWER = "/v1/payments/" + PMT + "/duplicate-answer";

    @Autowired MockMvc mvc;
    @MockitoBean PaymentProcess process;
    @MockitoBean SessionStore store;
    @MockitoBean JwtDecoder decoder;

    static RequestPostProcessor satish() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1001"))
                .authorities(new SimpleGrantedAuthority("SCOPE_payments:write"), new SimpleGrantedAuthority("SCOPE_payments:read"));
    }

    private static PaymentStatus waiting(State state, EarlierPayment earlier) {
        return new PaymentStatus(PMT, state, "SG_FAST_ACCOUNT", "100-200001-1", null, Money.ofMinor("SGD", 20000), null, null, null, null,
                Instant.parse("2026-12-14T10:00:00Z"), null, null, null, null, earlier);
    }

    @Test
    void aRepeatPaymentShowsOnlyTheEarlierPaymentMaskedWithAmountAndTime() throws Exception {
        when(process.find("bank-a", "C-1001", PMT)).thenReturn(Optional.of(waiting(State.PENDING,
                new EarlierPayment("Ben L***", Money.ofMinor("SGD", 20000), Instant.parse("2026-12-14T09:56:00Z")))));
        mvc.perform(get("/v1/payments/" + PMT).with(satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.duplicate.earlier.payeeNameMasked").value("Ben L***"))
                .andExpect(jsonPath("$.duplicate.earlier.amount.amountMinor").value(20000))
                .andExpect(jsonPath("$.duplicate.earlier.createdAt").value("2026-12-14T09:56:00Z"))
                .andExpect(jsonPath("$.duplicate.earlier.paymentId").doesNotExist())
                .andExpect(jsonPath("$.duplicate.earlier.accountId").doesNotExist());
    }

    @Test
    void aPaymentWithNoWarningHasNoDuplicate() throws Exception {
        when(process.find("bank-a", "C-1001", PMT)).thenReturn(Optional.of(waiting(State.PENDING, null)));
        mvc.perform(get("/v1/payments/" + PMT).with(satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.duplicate").doesNotExist());
    }

    @Test
    void anEndedPaymentNeverShowsAWarning() throws Exception {
        when(process.find("bank-a", "C-1001", PMT)).thenReturn(Optional.of(waiting(State.REJECTED,
                new EarlierPayment("Ben L***", Money.ofMinor("SGD", 20000), Instant.parse("2026-12-14T09:56:00Z")))));
        mvc.perform(get("/v1/payments/" + PMT).with(satish())).andExpect(status().isOk()).andExpect(jsonPath("$.duplicate").doesNotExist());
    }

    @Test
    void theDeclinedPaymentReadsBackWithItsOwnReasonAndWords() throws Exception {
        PaymentStatus s = new PaymentStatus(PMT, State.REJECTED, "SG_FAST_ACCOUNT", "100-200001-1", null, Money.ofMinor("SGD", 20000), null,
                "DUPLICATE_DECLINED", null, null, Instant.parse("2026-12-14T10:00:00Z"), Instant.parse("2026-12-14T10:01:00Z"));
        when(process.find("bank-a", "C-1001", PMT)).thenReturn(Optional.of(s));
        mvc.perform(get("/v1/payments/" + PMT).with(satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.reasonCode").value("DUPLICATE_DECLINED"))
                .andExpect(jsonPath("$.reasonMessage").value("You chose not to send it again. Nothing was sent and no money moved."));
    }

    @Test
    void satishAnswersDontSendAndTheTenantAndCustomerComeFromTheToken() throws Exception {
        mvc.perform(post(ANSWER).with(satish()).header("Idempotency-Key", "k-1").contentType(MediaType.APPLICATION_JSON)
                        // the body has no customer or tenant field; the call carries those of the token only
                        .content("{\"confirmed\":false}"))
                .andExpect(status().isAccepted()).andExpect(openApi().isValid(SPEC)).andExpect(header().string("Location", "/v1/payments/" + PMT))
                .andExpect(jsonPath("$.paymentId").value(PMT));
        verify(process).answerDuplicate("bank-a", "C-1001", "k-1", PMT, false);
    }

    @Test
    void satishAnswersSendAgain() throws Exception {
        mvc.perform(post(ANSWER).with(satish()).header("Idempotency-Key", "k-2").contentType(MediaType.APPLICATION_JSON).content("{\"confirmed\":true}"))
                .andExpect(status().isAccepted()).andExpect(openApi().isValid(SPEC));
        verify(process).answerDuplicate("bank-a", "C-1001", "k-2", PMT, true);
    }

    @Test
    void anAnswerWithoutConfirmedOrWithoutAKeyIsRefusedAndNothingIsSent() throws Exception {
        mvc.perform(post(ANSWER).with(satish()).header("Idempotency-Key", "k-3").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(post(ANSWER).with(satish()).contentType(MediaType.APPLICATION_JSON).content("{\"confirmed\":true}")).andExpect(status().is4xxClientError());
        verifyNoInteractions(process);
    }

    @Test
    void anotherCustomersPaymentAnswers404TheSameAsAnUnknownOne() throws Exception {
        doThrow(new Refused(404, "PAYMENT_NOT_FOUND", "The payment was refused.")).when(process).answerDuplicate(any(), any(), any(), any(), anyBoolean());
        mvc.perform(post(ANSWER).with(satish()).header("Idempotency-Key", "k-4").contentType(MediaType.APPLICATION_JSON).content("{\"confirmed\":true}"))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("PAYMENT_NOT_FOUND"))
                .andExpect(jsonPath("$.detail").value("There is no such payment for you."));
    }

    @Test
    void aSecondAnswerIs409PaymentNotWaitingInTheBffsOwnWords() throws Exception {
        doThrow(new Refused(409, "PAYMENT_NOT_WAITING", "upstream text must not show")).when(process)
                .answerDuplicate(any(), any(), any(), any(), anyBoolean());
        mvc.perform(post(ANSWER).with(satish()).header("Idempotency-Key", "k-5").contentType(MediaType.APPLICATION_JSON).content("{\"confirmed\":false}"))
                .andExpect(status().isConflict()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("PAYMENT_NOT_WAITING"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("upstream"))));
    }

    @Test
    void aFailedTokenExchangeIs503AndNothingWasSent() throws Exception {
        doThrow(new Refused(503, "SERVICE_UNAVAILABLE", "x", 2)).when(process).answerDuplicate(any(), any(), any(), any(), anyBoolean());
        mvc.perform(post(ANSWER).with(satish()).header("Idempotency-Key", "k-6").contentType(MediaType.APPLICATION_JSON).content("{\"confirmed\":true}"))
                .andExpect(status().isServiceUnavailable()).andExpect(header().string("Retry-After", "2"));
    }

    @Test
    void aCallerWithoutTheWriteScopeIsForbidden() throws Exception {
        mvc.perform(post(ANSWER).with(jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1001"))
                        .authorities(new SimpleGrantedAuthority("SCOPE_payments:read")))
                        .header("Idempotency-Key", "k-7").contentType(MediaType.APPLICATION_JSON).content("{\"confirmed\":true}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(process);
    }
}
