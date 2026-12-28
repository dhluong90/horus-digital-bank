package com.horus.bap.paymentsbff;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.session.SessionStore;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import java.util.Optional;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway.Challenge;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway.Issued;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway.Verified;
import java.time.Instant;
import java.util.Map;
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

/** The "Confirm it's you" routes (#372) against the BFF OpenAPI. iam is faked; its codes pass through unchanged. */
@SpringBootTest(properties = {"spring.kafka.listener.auto-startup=false"})
@AutoConfigureMockMvc
class StepUpBffApiTest {

    static final String SPEC = "api/openapi.yaml";
    static final String SUP = "sup_01JZ9K3Q7M8T3V5R4N6P2B1CFA";
    static final Map<String, String> PAYNOW = Map.of("proxyType", "MOBILE", "proxyValue", "+6591234567", "accountId", "acc_01JZ0000000000000000000002");
    static final String BODY = "{\"action\":\"PROXY_REGISTER\",\"method\":\"PASSKEY\",\"binding\":{\"proxyType\":\"MOBILE\","
            + "\"proxyValue\":\"+6591234567\",\"accountId\":\"acc_01JZ0000000000000000000002\"}}";
    static final Challenge PENDING = new Challenge(SUP, "PROXY_REGISTER", "PASSKEY", "PENDING", Instant.parse("2026-12-10T09:03:00Z"), 5, Map.of());
    static final String PMT = "pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA";
    static final PaymentStatus ORDER_SGD_100 = new PaymentStatus(PMT, PaymentStatus.State.PENDING, "SG_FAST_ACCOUNT",
            "acc_01JZ0000000000000000000001", null, Money.ofMinor("SGD", 10000), "Rent", null, null, null,
            Instant.parse("2026-12-10T09:00:00Z"), null);

    @Autowired MockMvc mvc;
    @MockitoBean StepUpGateway iam;
    @MockitoBean PaymentProcess process;
    @MockitoBean SessionStore store;
    @MockitoBean JwtDecoder decoder;

    static RequestPostProcessor satish() {
        return customer("C-1001");
    }

    static RequestPostProcessor satish(String device) {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1001").claim("device_id", device))
                .authorities(new SimpleGrantedAuthority("SCOPE_payments:write"), new SimpleGrantedAuthority("SCOPE_payments:read"));
    }

    @Test
    void satishStartsAStepUpToLinkPayNowForHisOwnTenantAndParty() throws Exception {
        when(iam.challenge(eq("bank-a"), eq("C-1001"), eq("k-1"), eq("PROXY_REGISTER"), eq("PASSKEY"), eq(PAYNOW),
                eq(new StepUpGateway.Display(null, null, "****4567"))))
                .thenReturn(new Issued(PENDING, false));
        mvc.perform(post("/v1/payments/step-ups").with(satish()).header("Idempotency-Key", "k-1").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.challengeId").value(SUP)).andExpect(jsonPath("$.attemptsRemaining").value(5));
    }

    @Test
    void aReplayIsAnswered200WithTheReplayHeader() throws Exception {
        when(iam.challenge(any(), any(), eq("k-2"), any(), any(), any(), any())).thenReturn(new Issued(PENDING, true));
        mvc.perform(post("/v1/payments/step-ups").with(satish()).header("Idempotency-Key", "k-2").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(header().string("Idempotency-Replayed", "true"));
    }

    @Test
    void aVerifiedStepUpCarriesItsOneTimeToken() throws Exception {
        when(iam.verify("bank-a", "C-1001", "k-3", SUP, "246810")).thenReturn(new Verified(SUP, "VERIFIED",
                "sut_AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", "PASSKEY", Instant.parse("2026-12-10T09:05:00Z")));
        mvc.perform(post("/v1/payments/step-ups/" + SUP + "/verify").with(satish()).header("Idempotency-Key", "k-3")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"proof\":\"246810\"}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.status").value("VERIFIED"));
    }

    @Test
    void wrongExpiredAndLockedProofsPassThroughWithIamsCodes() throws Exception {
        String[][] cases = {{"STEP_UP_PROOF_INVALID", "422"}, {"STEP_UP_EXPIRED", "422"}, {"STEP_UP_LOCKED", "422"},
            {"STEP_UP_ALREADY_VERIFIED", "409"}, {"STEP_UP_NOT_FOUND", "404"}};
        for (String[] c : cases) {
            String key = "k-" + c[0];
            when(iam.verify(any(), any(), eq(key), any(), any())).thenThrow(new StepUpGateway.Refused(Integer.parseInt(c[1]), c[0], "refused"));
            mvc.perform(post("/v1/payments/step-ups/" + SUP + "/verify").with(satish()).header("Idempotency-Key", key)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"proof\":\"111111\"}"))
                    .andExpect(status().is(Integer.parseInt(c[1]))).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value(c[0]));
        }
    }

    @Test
    void iamDownIs503AndNothingIsChanged() throws Exception {
        when(iam.challenge(any(), any(), eq("k-4"), any(), any(), any(), any())).thenThrow(new StepUpGateway.Unavailable("down", null));
        mvc.perform(post("/v1/payments/step-ups").with(satish()).header("Idempotency-Key", "k-4").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isServiceUnavailable()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"));
    }

    @Test
    void signingAnOrderBindsTheStoredAmountAndPayeeNotWhatTheAppSent() throws Exception {
        when(process.find("bank-a", "C-1001", PMT)).thenReturn(Optional.of(ORDER_SGD_100));
        // The case read shows the other bank's account masked only; the binding needs bankCode:accountNumber as payments rebuilds it.
        when(process.findCreditor("bank-a", "C-1001", PMT)).thenReturn(Optional.of(
                new PaymentProcess.StoredCreditor("0123456789", "DBSSSGSG")));
        Map<String, String> facts = Map.of("paymentId", PMT, "debtorAccountId", "acc_01JZ0000000000000000000001",
                "creditorRef", "DBSSSGSG:0123456789", "currency", "SGD", "amountMinor", "10000");
        when(iam.challenge(eq("bank-a"), eq("C-1001"), eq("k-6"), eq("PAYMENT_ORDER_SIGN"), eq(null), eq(facts),
                eq(new StepUpGateway.Display("SGD", 10000L, "DBSSSGSG ****6789"))))
                .thenReturn(new Issued(new Challenge(SUP, "PAYMENT_ORDER_SIGN", "SMS_OTP", "PENDING", Instant.parse("2026-12-10T09:03:00Z"), 5,
                        Map.of()), false));
        // The app claims SGD 1 to another account; the BFF ignores everything but the payment id.
        mvc.perform(post("/v1/payments/step-ups").with(satish()).header("Idempotency-Key", "k-6").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"PAYMENT_ORDER_SIGN\",\"binding\":{\"paymentId\":\"" + PMT + "\",\"amountMinor\":\"100\","
                                + "\"creditorRef\":\"OCBCSGSG:999\"}}"))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.action").value("PAYMENT_ORDER_SIGN"));
    }

    /** #317: a bill has no account number; its binding is the biller code, as payments rebuilds it. It used to fail with a NullPointerException. */
    @Test
    void signingABillBindsTheBillerCodeInsteadOfAnAccount() throws Exception {
        when(process.find("bank-a", "C-1001", PMT)).thenReturn(Optional.of(ORDER_SGD_100));
        when(process.findCreditor("bank-a", "C-1001", PMT)).thenReturn(Optional.of(
                new PaymentProcess.StoredCreditor(null, null, null, null, null, "SINGTEL")));
        Map<String, String> facts = Map.of("paymentId", PMT, "debtorAccountId", "acc_01JZ0000000000000000000001",
                "creditorRef", "SINGTEL", "currency", "SGD", "amountMinor", "10000");
        when(iam.challenge(eq("bank-a"), eq("C-1001"), eq("k-bill"), eq("PAYMENT_ORDER_SIGN"), eq(null), eq(facts),
                eq(new StepUpGateway.Display("SGD", 10000L, "SINGTEL"))))
                .thenReturn(new Issued(new Challenge(SUP, "PAYMENT_ORDER_SIGN", "SMS_OTP", "PENDING", Instant.parse("2026-12-10T09:03:00Z"), 5,
                        Map.of()), false));
        mvc.perform(post("/v1/payments/step-ups").with(satish()).header("Idempotency-Key", "k-bill").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"PAYMENT_ORDER_SIGN\",\"binding\":{\"paymentId\":\"" + PMT + "\"}}"))
                .andExpect(status().isCreated());
    }

    @Test
    void signingAnUnknownOrderIs404AndIamIsNotCalled() throws Exception {
        when(process.find("bank-a", "C-1001", PMT)).thenReturn(Optional.empty());
        mvc.perform(post("/v1/payments/step-ups").with(satish()).header("Idempotency-Key", "k-7").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"PAYMENT_ORDER_SIGN\",\"binding\":{\"paymentId\":\"" + PMT + "\"}}"))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("PAYMENT_NOT_FOUND"));
        verifyNoInteractions(iam);
    }

    @Test
    void aLockedOutCustomerSeesIams423() throws Exception {
        when(iam.challenge(any(), any(), eq("k-8"), any(), any(), any(), any()))
                .thenThrow(new StepUpGateway.Refused(423, "STEP_UP_CUSTOMER_LOCKED", "Step-up is locked for now."));
        mvc.perform(post("/v1/payments/step-ups").with(satish()).header("Idempotency-Key", "k-8").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isLocked()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("STEP_UP_CUSTOMER_LOCKED"));
    }

    @Test
    void aReadOnlyTokenCannotStartAStepUp() throws Exception {
        var readOnly = jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1001"))
                .authorities(new SimpleGrantedAuthority("SCOPE_payments:read"));
        mvc.perform(post("/v1/payments/step-ups").with(readOnly).header("Idempotency-Key", "k-5").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isForbidden());
        verifyNoInteractions(iam);
    }

    private static final String TOKEN = "sut_AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";

    @Test
    void satishSendsTheApprovalAndTheBffNeverSpendsIt() throws Exception {
        mvc.perform(post("/v1/payments/" + PMT + "/step-up").with(satish()).header("Idempotency-Key", "k-s1")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\"" + TOKEN + "\"}"))
                .andExpect(status().isAccepted()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.paymentId").value(PMT))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Location", "/v1/payments/" + PMT))
                .andExpect(jsonPath("$.status").value("PENDING"));
        org.mockito.Mockito.verify(process).sendStepUpToken("bank-a", "C-1001", "k-s1", PMT, TOKEN, null);
        // The token goes to the process only: no consume at iam from the BFF (ADR-0010 SU-15).
        verifyNoInteractions(iam);
    }

    @Test
    void theDeviceOfTheVerifiedSessionGoesWithTheConfirmationAndAHeaderOfTheAppIsIgnored() throws Exception {
        mvc.perform(post("/v1/payments/" + PMT + "/step-up").with(satish("dev_satish")).header("Idempotency-Key", "k-dev")
                        .header("X-Device-Id", "dev_older").contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\"" + TOKEN + "\"}"))
                .andExpect(status().isAccepted());
        org.mockito.Mockito.verify(process).sendStepUpToken("bank-a", "C-1001", "k-dev", PMT, TOKEN, "dev_satish");
    }

    @Test
    void theErrorCodesOfTheProcessReachTheAppUnchanged() throws Exception {
        Object[][] cases = {{409, "PAYMENT_NOT_PENDING"}, {409, "DEVICE_NOT_ALLOWED_YET"}, {422, "STEP_UP_INVALID"}, {503, "STEP_UP_UNAVAILABLE"}, {404, "PAYMENT_NOT_FOUND"}};
        for (Object[] c : cases) {
            String key = "k-e-" + c[1];
            org.mockito.Mockito.doThrow(new PaymentProcess.Refused((Integer) c[0], (String) c[1], "refused")).when(process)
                    .sendStepUpToken(any(), any(), eq(key), any(), any(), any());
            mvc.perform(post("/v1/payments/" + PMT + "/step-up").with(satish()).header("Idempotency-Key", key)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\"" + TOKEN + "\"}"))
                    .andExpect(status().is((Integer) c[0])).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value(c[1]));
        }
    }

    @Test
    void aStepUpRefusalWithAnUnlistedCodeAndUpstreamTextIsToldInTheBffsWordsOnly() throws Exception {
        when(iam.challenge(any(), any(), eq("k-leak"), any(), any(), any(), any()))
                .thenThrow(new StepUpGateway.Refused(422, "ACCOUNT_RESTRICTED", "Customer ROHAN is under control C-17"));
        mvc.perform(post("/v1/payments/step-ups").with(satish()).header("Idempotency-Key", "k-leak").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("PAYMENT_DECLINED"))
                .andExpect(jsonPath("$.detail").value(com.horus.bap.paymentsbff.domain.model.RefusalWording.GENERIC))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().string(
                        org.hamcrest.Matchers.not(org.hamcrest.Matchers.anyOf(org.hamcrest.Matchers.containsString("ROHAN"),
                                org.hamcrest.Matchers.containsString("ACCOUNT_RESTRICTED"), org.hamcrest.Matchers.containsString("C-17")))));
    }

    @Test
    void findAndSendStepUpTokenRefusalsWithARawCodeAreFiltered() throws Exception {
        Object[][] cases = {{"aml_hit", "k-f1"}, {"ACCOUNT_RESTRICTED", "k-f2"}};
        for (Object[] c : cases) {
            String key = (String) c[1];
            org.mockito.Mockito.doThrow(new PaymentProcess.Refused(422, (String) c[0], "Creditor ROHAN SHOP")).when(process)
                    .sendStepUpToken(any(), any(), eq(key), any(), any(), any());
            mvc.perform(post("/v1/payments/" + PMT + "/step-up").with(satish()).header("Idempotency-Key", key)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\"" + TOKEN + "\"}"))
                    .andExpect(jsonPath("$.code").value("PAYMENT_DECLINED")).andExpect(jsonPath("$.detail").value(
                            com.horus.bap.paymentsbff.domain.model.RefusalWording.GENERIC));
        }
        when(process.find("bank-a", "C-1001", PMT)).thenThrow(new PaymentProcess.Refused(422, "aml_hit", "AML match for ROHAN"));
        mvc.perform(post("/v1/payments/step-ups").with(satish()).header("Idempotency-Key", "k-f3").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"PAYMENT_ORDER_SIGN\",\"binding\":{\"paymentId\":\"" + PMT + "\"}}"))
                .andExpect(jsonPath("$.code").value("PAYMENT_DECLINED")).andExpect(jsonPath("$.detail").value(
                        com.horus.bap.paymentsbff.domain.model.RefusalWording.GENERIC));
    }

    @Test
    void aMissingTokenIsRefusedBeforeAnyCall() throws Exception {
        mvc.perform(post("/v1/payments/" + PMT + "/step-up").with(satish()).header("Idempotency-Key", "k-s2")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\" \"}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC));
        verifyNoInteractions(process);
    }

    @Test
    void aCustomerWhoSendsTokensTooFastIsRefusedWithRetryAfterAndTheProcessIsNotCalled() throws Exception {
        for (int i = 1; i <= 5; i++) {
            mvc.perform(post("/v1/payments/" + PMT + "/step-up").with(rohan()).header("Idempotency-Key", "k-r" + i)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\"" + TOKEN + "\"}")).andExpect(status().isAccepted());
        }
        mvc.perform(post("/v1/payments/" + PMT + "/step-up").with(rohan()).header("Idempotency-Key", "k-r6")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\"" + TOKEN + "\"}"))
                .andExpect(status().isTooManyRequests()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("STEP_UP_RATE_LIMITED")).andExpect(header().exists("Retry-After"));
        org.mockito.Mockito.verify(process, org.mockito.Mockito.times(5)).sendStepUpToken(eq("bank-a"), eq("C-1002"), any(), eq(PMT), eq(TOKEN), any());
        // Another customer is not affected by Rohan's limit.
        mvc.perform(post("/v1/payments/" + PMT + "/step-up").with(customer("C-1009")).header("Idempotency-Key", "k-r7")
                .contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\"" + TOKEN + "\"}")).andExpect(status().isAccepted());
    }

    static RequestPostProcessor rohan() {
        return customer("C-1002");
    }

    static RequestPostProcessor customer(String id) {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", id))
                .authorities(new SimpleGrantedAuthority("SCOPE_payments:write"), new SimpleGrantedAuthority("SCOPE_payments:read"));
    }
}
