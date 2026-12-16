package com.horus.bap.paymentsbff;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.session.SessionStore;
import com.horus.bap.paymentsbff.application.port.out.DirectDebitsGateway;
import com.horus.bap.paymentsbff.application.port.out.DirectDebitsGateway.Done;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.domain.model.DirectDebit;
import com.horus.bap.paymentsbff.domain.model.DirectDebit.Amount;
import com.horus.bap.paymentsbff.domain.model.DirectDebit.Debit;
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

/**
 * GIRO direct-debit routes (#313, #314) against the BFF OpenAPI, with payments faked at its port. Harbour Life Insurance asks Satish
 * (C-1001) for at most SGD 500 a collection.
 */
@SpringBootTest(properties = {"spring.kafka.listener.auto-startup=false"})
@AutoConfigureMockMvc
class DirectDebitsBffApiTest {

    static final String SPEC = "api/openapi.yaml";
    static final String TOKEN = "sut_AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    static final DirectDebit ACTIVE = new DirectDebit("MND-1", "ACTIVE", "100-200001-1", "B-INS-0042", "Harbour Life Insurance", "POL-8841",
            new Amount("SGD", 50000), new Amount("SGD", 30000), Instant.parse("2026-12-16T08:00:00Z"), Instant.parse("2026-12-23T08:00:00Z"),
            Instant.parse("2026-12-16T08:10:00Z"), null, false, false,
            List.of(new Debit("DBT-1", new Amount("SGD", 12000), "ACCEPTED", null, false, Instant.parse("2026-12-16T09:00:00Z"))));

    @Autowired MockMvc mvc;
    @MockitoBean DirectDebitsGateway payments;
    @MockitoBean PaymentProcess process;
    @MockitoBean SessionStore store;
    @MockitoBean JwtDecoder decoder;

    static RequestPostProcessor customer(String id) {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", id))
                .authorities(new SimpleGrantedAuthority("SCOPE_payments:write"), new SimpleGrantedAuthority("SCOPE_payments:read"));
    }

    @Test
    void satishSeesHisDirectDebitsWithTheLastDebitsAndOnlyHis() throws Exception {
        when(payments.list("bank-a", "C-1001")).thenReturn(List.of(ACTIVE));
        mvc.perform(get("/v1/payments/direct-debits").with(customer("C-1001"))).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.directDebits[0].billerName").value("Harbour Life Insurance"))
                .andExpect(jsonPath("$.directDebits[0].recentDebits[0].debitId").value("DBT-1"));
        verify(payments, never()).list(any(), eq("C-1002"));
    }

    @Test
    void approvingTakesTheCustomerFromTheTokenNotTheBodyAndAReplayIs200() throws Exception {
        Amount limit = new Amount("SGD", 30000);
        when(payments.approve("bank-a", "C-1002", "k-1", "MND-1", limit, TOKEN)).thenReturn(new Done(ACTIVE, true));
        mvc.perform(post("/v1/payments/direct-debits/MND-1:approve").with(customer("C-1002")).header("Idempotency-Key", "k-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"perDebitLimit\":{\"currency\":\"SGD\",\"amountMinor\":30000},\"stepUpToken\":\"" + TOKEN + "\"}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(header().string("Idempotency-Replayed", "true"));
        verify(payments, never()).approve(any(), eq("C-1001"), any(), any(), any(), any());
    }

    @Test
    void approvingOrCancellingWithoutAStepUpTokenIsRefusedBeforePaymentsAndLoweringNeedsNone() throws Exception {
        mvc.perform(post("/v1/payments/direct-debits/MND-1:approve").with(customer("C-1001")).header("Idempotency-Key", "k-2")
                .contentType(MediaType.APPLICATION_JSON).content("{\"perDebitLimit\":{\"currency\":\"SGD\",\"amountMinor\":30000}}"))
                .andExpect(status().isUnprocessableContent());
        mvc.perform(post("/v1/payments/direct-debits/MND-1:cancel").with(customer("C-1001")).header("Idempotency-Key", "k-3")
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnprocessableContent());
        verify(payments, never()).approve(any(), any(), any(), any(), any(), any());
        verify(payments, never()).cancel(any(), any(), any(), any(), any());

        when(payments.setLimit("bank-a", "C-1001", "k-4", "MND-1", new Amount("SGD", 20000), null)).thenReturn(new Done(ACTIVE, false));
        mvc.perform(post("/v1/payments/direct-debits/MND-1:set-limit").with(customer("C-1001")).header("Idempotency-Key", "k-4")
                .contentType(MediaType.APPLICATION_JSON).content("{\"perDebitLimit\":{\"currency\":\"SGD\",\"amountMinor\":20000}}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC));
    }

    @Test
    void anotherCustomersDirectDebitIsA404WithTheBanksWording() throws Exception {
        when(payments.get("bank-a", "C-1002", "MND-1")).thenThrow(new PaymentProcess.Refused(404, "MANDATE_NOT_FOUND",
                "There is no direct debit like this for you.", null));
        mvc.perform(get("/v1/payments/direct-debits/MND-1").with(customer("C-1002"))).andExpect(status().isNotFound())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("MANDATE_NOT_FOUND"));
    }
}
