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

import com.horus.bap.commons.session.SessionStore;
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
    static final Challenge PENDING = new Challenge(SUP, "PROXY_REGISTER", "PASSKEY", "PENDING", Instant.parse("2026-12-10T09:03:00Z"), 5);

    @Autowired MockMvc mvc;
    @MockitoBean StepUpGateway iam;
    @MockitoBean PaymentProcess process;
    @MockitoBean SessionStore store;
    @MockitoBean JwtDecoder decoder;

    static RequestPostProcessor satish() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1001"))
                .authorities(new SimpleGrantedAuthority("SCOPE_payments:write"), new SimpleGrantedAuthority("SCOPE_payments:read"));
    }

    @Test
    void satishStartsAStepUpToLinkPayNowForHisOwnTenantAndParty() throws Exception {
        when(iam.challenge(eq("bank-a"), eq("C-1001"), eq("k-1"), eq("PROXY_REGISTER"), eq("PASSKEY"), eq(PAYNOW)))
                .thenReturn(new Issued(PENDING, false));
        mvc.perform(post("/v1/payments/step-ups").with(satish()).header("Idempotency-Key", "k-1").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.challengeId").value(SUP)).andExpect(jsonPath("$.attemptsRemaining").value(5));
    }

    @Test
    void aReplayIsAnswered200WithTheReplayHeader() throws Exception {
        when(iam.challenge(any(), any(), eq("k-2"), any(), any(), any())).thenReturn(new Issued(PENDING, true));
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
        when(iam.challenge(any(), any(), eq("k-4"), any(), any(), any())).thenThrow(new StepUpGateway.Unavailable("down", null));
        mvc.perform(post("/v1/payments/step-ups").with(satish()).header("Idempotency-Key", "k-4").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isServiceUnavailable()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"));
    }

    @Test
    void aReadOnlyTokenCannotStartAStepUp() throws Exception {
        var readOnly = jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1001"))
                .authorities(new SimpleGrantedAuthority("SCOPE_payments:read"));
        mvc.perform(post("/v1/payments/step-ups").with(readOnly).header("Idempotency-Key", "k-5").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isForbidden());
        verifyNoInteractions(iam);
    }
}
