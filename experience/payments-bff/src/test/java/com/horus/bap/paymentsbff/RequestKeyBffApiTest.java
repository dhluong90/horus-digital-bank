package com.horus.bap.paymentsbff;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.session.SessionStore;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.RequestKeyRead;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.RequestKeyState;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * What became of a request key: Satish Kumar (C-1001, bank-a) lost the answer to a S$250.00 transfer and asks. The customer and the tenant
 * are the token's; payment-process is faked.
 */
@SpringBootTest(properties = {"spring.kafka.listener.auto-startup=false"})
@AutoConfigureMockMvc
class RequestKeyBffApiTest {

    static final String SPEC = "api/openapi.yaml";
    static final String PMT = "pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFB";

    @Autowired MockMvc mvc;
    @MockitoBean PaymentProcess process;
    @MockitoBean SessionStore store;
    @MockitoBean JwtDecoder decoder;

    static RequestPostProcessor customer(String tenant, String customer) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant).claim("customer_id", customer))
                .authorities(new SimpleGrantedAuthority("SCOPE_payments:read"));
    }

    @Test
    void aStartedKeyAnswersStartedWithThePaymentIdAndIsNeverCached() throws Exception {
        when(process.readRequestKey("bank-a", "C-1001", "k-1")).thenReturn(new RequestKeyRead(RequestKeyState.STARTED, PMT));

        mvc.perform(get("/v1/payments/requests/k-1").with(customer("bank-a", "C-1001"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.state").value("STARTED")).andExpect(jsonPath("$.paymentId").value(PMT));
        // The customer and the tenant are the token's; the request names neither.
        verify(process).readRequestKey("bank-a", "C-1001", "k-1");
    }

    @Test
    void aClaimStillRunningOrTakenOverAnswersInProgressWithoutAPaymentId() throws Exception {
        when(process.readRequestKey("bank-a", "C-1001", "k-2")).thenReturn(new RequestKeyRead(RequestKeyState.IN_PROGRESS, null));

        mvc.perform(get("/v1/payments/requests/k-2").with(customer("bank-a", "C-1001"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.state").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.paymentId").doesNotExist());
    }

    @Test
    void anotherCustomersOrAnotherTenantsKeyAnswersNoneBecauseOnlyTheTokensCustomerIsAsked() throws Exception {
        when(process.readRequestKey(any(), any(), any())).thenReturn(new RequestKeyRead(RequestKeyState.NONE, null));

        mvc.perform(get("/v1/payments/requests/k-3").with(customer("bank-a", "C-1002"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.state").value("NONE")).andExpect(jsonPath("$.paymentId").doesNotExist());
        mvc.perform(get("/v1/payments/requests/k-3").with(customer("bank-b", "C-1001"))).andExpect(status().isOk());
        verify(process).readRequestKey("bank-a", "C-1002", "k-3");
        verify(process).readRequestKey("bank-b", "C-1001", "k-3");
    }

    @Test
    void anErrorBelowIsNotAnAnswer() throws Exception {
        doThrow(new PaymentProcess.Unavailable("payment-process unreachable", null)).when(process).readRequestKey(any(), any(), any());

        mvc.perform(get("/v1/payments/requests/k-4").with(customer("bank-a", "C-1001"))).andExpect(status().is5xxServerError());
    }

    @Test
    void theReadNeedsTheReadScope() throws Exception {
        mvc.perform(get("/v1/payments/requests/k-5").with(jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1001"))
                .authorities(new SimpleGrantedAuthority("SCOPE_payments:write")))).andExpect(status().isForbidden());
    }
}
