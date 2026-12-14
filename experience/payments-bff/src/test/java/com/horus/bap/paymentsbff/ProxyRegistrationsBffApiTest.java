package com.horus.bap.paymentsbff;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.session.SessionStore;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.application.port.out.ProxyRegistrationsGateway;
import com.horus.bap.paymentsbff.application.port.out.ProxyRegistrationsGateway.Registered;
import com.horus.bap.paymentsbff.domain.model.ProxyRegistration;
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

/** PayNow registration routes (#295) against the BFF OpenAPI. The payments service is faked at its port; its codes pass through. */
@SpringBootTest(properties = {"spring.kafka.listener.auto-startup=false"})
@AutoConfigureMockMvc
class ProxyRegistrationsBffApiTest {

    static final String SPEC = "api/openapi.yaml";
    static final String ID = "ppr_01JZ9K3Q7M8T3V5R4N6P2B1CFA";
    static final String TOKEN = "sut_AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    static final String BODY = "{\"proxyType\":\"MOBILE\",\"proxyValue\":\"+6591234567\",\"accountId\":\"100-200001-1\",\"stepUpToken\":\"" + TOKEN + "\"}";
    static final ProxyRegistration SATISH = new ProxyRegistration(ID, "MOBILE", "****4567", "100-200001-1", "S***** K****",
            Instant.parse("2026-12-11T09:12:45Z"));

    @Autowired MockMvc mvc;
    @MockitoBean ProxyRegistrationsGateway payments;
    @MockitoBean PaymentProcess process;
    @MockitoBean SessionStore store;
    @MockitoBean JwtDecoder decoder;

    static RequestPostProcessor customer(String id) {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", id))
                .authorities(new SimpleGrantedAuthority("SCOPE_payments:write"), new SimpleGrantedAuthority("SCOPE_payments:read"));
    }

    @Test
    void satishLinksHisMobileAsHimselfAndOnlyTheMaskedFormComesBack() throws Exception {
        when(payments.register("bank-a", "C-1001", "k-1", "MOBILE", "+6591234567", "100-200001-1", TOKEN)).thenReturn(new Registered(SATISH, false));
        mvc.perform(post("/v1/payments/proxy-registrations").with(customer("C-1001")).header("Idempotency-Key", "k-1")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(header().string("Location", "/v1/payments/proxy-registrations/" + ID))
                .andExpect(jsonPath("$.maskedProxy").value("****4567")).andExpect(jsonPath("$.maskedName").value("S***** K****"));
    }

    @Test
    void aBodyCannotNameAnotherCustomer() throws Exception {
        when(payments.register(eq("bank-a"), eq("C-1002"), any(), any(), any(), any(), any())).thenReturn(new Registered(SATISH, false));
        mvc.perform(post("/v1/payments/proxy-registrations").with(customer("C-1002")).header("Idempotency-Key", "k-2")
                .contentType(MediaType.APPLICATION_JSON).content(BODY.replace("}", ",\"customerId\":\"C-1001\"}"))).andExpect(status().isCreated());
        verify(payments, never()).register(any(), eq("C-1001"), any(), any(), any(), any(), any());
    }

    @Test
    void aReplayIs200WithTheReplayHeader() throws Exception {
        when(payments.register(any(), any(), eq("k-3"), any(), any(), any(), any())).thenReturn(new Registered(SATISH, true));
        mvc.perform(post("/v1/payments/proxy-registrations").with(customer("C-1003")).header("Idempotency-Key", "k-3")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(header().string("Idempotency-Replayed", "true"));
    }

    @Test
    void documentedRefusalsPassThroughWithFixedPlainMessages() throws Exception {
        String[][] cases = {{"PROXY_ALREADY_REGISTERED", "409"}, {"PROXY_REGISTERED_AT_OTHER_BANK", "409"}, {"PROXY_NOT_OWNED", "422"},
            {"STEP_UP_INVALID", "422"}, {"ACCOUNT_NOT_FOUND", "404"}};
        int n = 0;
        for (String[] c : cases) {
            String who = "C-20" + n++;
            when(payments.register(eq("bank-a"), eq(who), any(), any(), any(), any(), any()))
                    .thenThrow(new PaymentProcess.Refused(Integer.parseInt(c[1]), c[0], "upstream words that must not be echoed"));
            mvc.perform(post("/v1/payments/proxy-registrations").with(customer(who)).header("Idempotency-Key", "k-" + c[0])
                            .contentType(MediaType.APPLICATION_JSON).content(BODY))
                    .andExpect(status().is(Integer.parseInt(c[1]))).andExpect(openApi().isValid(SPEC))
                    .andExpect(jsonPath("$.code").value(c[0]));
        }
    }

    @Test
    void refusedRegistrationAttemptsCountAgainstTheLimit() throws Exception {
        when(payments.register(eq("bank-a"), eq("C-3009"), any(), any(), any(), any(), any()))
                .thenThrow(new PaymentProcess.Refused(422, "STEP_UP_INVALID", "x"));
        for (int i = 0; i < 5; i++) {
            mvc.perform(post("/v1/payments/proxy-registrations").with(customer("C-3009")).header("Idempotency-Key", "k-x" + i)
                    .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isUnprocessableContent());
        }
        mvc.perform(post("/v1/payments/proxy-registrations").with(customer("C-3009")).header("Idempotency-Key", "k-x5")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("STEP_UP_RATE_LIMITED"));
    }

    @Test
    void replaysOfTheSameRegistrationKeyDoNotSpendTheBudget() throws Exception {
        when(payments.register(eq("bank-a"), eq("C-3010"), any(), any(), any(), any(), any())).thenReturn(new Registered(SATISH, true));
        for (int i = 0; i < 10; i++) {
            mvc.perform(post("/v1/payments/proxy-registrations").with(customer("C-3010")).header("Idempotency-Key", "k-same")
                    .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isOk());
        }
        when(payments.register(eq("bank-a"), eq("C-3010"), any(), any(), any(), any(), any())).thenReturn(new Registered(SATISH, false));
        for (int i = 0; i < 5; i++) {
            mvc.perform(post("/v1/payments/proxy-registrations").with(customer("C-3010")).header("Idempotency-Key", "k-f" + i)
                    .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isCreated());
        }
        mvc.perform(post("/v1/payments/proxy-registrations").with(customer("C-3010")).header("Idempotency-Key", "k-f5")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void tokenSubmissionsAreLimitedPerCustomerAndAnUnreachablePaymentsServiceIs503() throws Exception {
        when(payments.register(eq("bank-a"), eq("C-3001"), any(), any(), any(), any(), any())).thenReturn(new Registered(SATISH, false));
        for (int i = 0; i < 5; i++) {
            mvc.perform(post("/v1/payments/proxy-registrations").with(customer("C-3001")).header("Idempotency-Key", "k-r" + i)
                    .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isCreated());
        }
        mvc.perform(post("/v1/payments/proxy-registrations").with(customer("C-3001")).header("Idempotency-Key", "k-r5")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isTooManyRequests()).andExpect(openApi().isValid(SPEC)).andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("STEP_UP_RATE_LIMITED"));
        // another customer is not affected
        when(payments.register(eq("bank-a"), eq("C-3002"), any(), any(), any(), any(), any()))
                .thenThrow(new PaymentProcess.Unavailable("down", null));
        mvc.perform(post("/v1/payments/proxy-registrations").with(customer("C-3002")).header("Idempotency-Key", "k-u")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isServiceUnavailable()).andExpect(openApi().isValid(SPEC));
    }

    @Test
    void missingFieldsAreRefusedWithoutCallingPayments() throws Exception {
        mvc.perform(post("/v1/payments/proxy-registrations").with(customer("C-1001")).header("Idempotency-Key", "k-4")
                .contentType(MediaType.APPLICATION_JSON).content("{\"proxyType\":\"MOBILE\"}")).andExpect(status().isUnprocessableContent());
        verify(payments, never()).register(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void listAndRemoveAreForTheSignedInCustomer() throws Exception {
        when(payments.list("bank-a", "C-1001")).thenReturn(List.of(SATISH));
        mvc.perform(get("/v1/payments/proxy-registrations").with(customer("C-1001"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.registrations[0].registrationId").value(ID));
        mvc.perform(delete("/v1/payments/proxy-registrations/" + ID).with(customer("C-1001")).header("Idempotency-Key", "d-1"))
                .andExpect(status().isNoContent()).andExpect(openApi().isValid(SPEC));
        verify(payments).remove("bank-a", "C-1001", "d-1", ID);
        when(payments.list("bank-a", "C-1002")).thenReturn(List.of());
        mvc.perform(get("/v1/payments/proxy-registrations").with(customer("C-1002"))).andExpect(jsonPath("$.registrations.length()").value(0));
    }

    @Test
    void anotherCustomersRegistrationIsTheSame404AsAnUnknownOne() throws Exception {
        org.mockito.Mockito.doThrow(new PaymentProcess.Refused(404, "PROXY_REGISTRATION_NOT_FOUND", "x"))
                .when(payments).remove("bank-a", "C-1002", "d-2", ID);
        mvc.perform(delete("/v1/payments/proxy-registrations/" + ID).with(customer("C-1002")).header("Idempotency-Key", "d-2"))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("PROXY_REGISTRATION_NOT_FOUND"));
    }
}
