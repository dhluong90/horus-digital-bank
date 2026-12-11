package com.horus.bap.paymentsbff;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.paymentsbff.application.port.out.PayeeDirectory;
import com.horus.bap.paymentsbff.application.port.out.PayeeDirectory.NewPayee;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.application.port.out.PaymentsGateway;
import com.horus.bap.paymentsbff.domain.model.Payee;
import com.horus.bap.commons.session.SessionStore;
import java.time.Instant;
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
 * #294: add, rename and delete a payee through the BFF. The customer service owns the payee and spends the step-up; the BFF relays
 * the one-time token for that call, runs the name check for a proxy, limits attempts per customer, and never shows another customer's payee.
 */
@SpringBootTest(properties = {"spring.kafka.listener.auto-startup=false"})
@AutoConfigureMockMvc
class PayeeChangesApiTest {

    static final String SPEC = "api/openapi.yaml";
    static final String TOKEN = "sut_payeechangepayeechangepayeechange00000";
    static final Instant T = Instant.parse("2026-12-12T01:00:00Z");

    @Autowired MockMvc mvc;
    @MockitoBean PaymentsGateway payments;
    @MockitoBean PayeeDirectory directory;
    @MockitoBean PaymentProcess process;
    @MockitoBean SessionStore store;
    @MockitoBean JwtDecoder decoder;

    static RequestPostProcessor customer(String id) {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", id))
                .authorities(new SimpleGrantedAuthority("SCOPE_payments:write"), new SimpleGrantedAuthority("SCOPE_payments:read"));
    }

    static Payee rohan(String party) {
        return new Payee("pye_1", party, "Rohan at DBS", "0123456789", "DBSSSGSG", null, null, true, T, true);
    }

    static final String DBS = "{\"name\":\"Rohan at DBS\",\"accountNumber\":\"0123456789\",\"bankCode\":\"DBSSSGSG\"}";

    @Test
    void satishAddsAnAccountAndTheTokenIsRelayedForThatOneCall() throws Exception {
        var expected = new NewPayee("Rohan at DBS", "0123456789", "DBSSSGSG", null, null);
        when(directory.add("bank-a", "C-1001", "pa-1", TOKEN, expected)).thenReturn(rohan("C-1001"));
        String body = mvc.perform(post("/v1/payments/payees").with(customer("C-1001")).header("Idempotency-Key", "pa-1")
                        .header("X-Step-Up-Token", TOKEN).contentType(MediaType.APPLICATION_JSON).content(DBS))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.newPayee").value(true)).andExpect(jsonPath("$.partyId").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain(TOKEN);
        verify(directory).add("bank-a", "C-1001", "pa-1", TOKEN, expected); // the customer is the token's, the body has no party
    }

    @Test
    void withoutAStepUpTokenNothingIsCalled() throws Exception {
        mvc.perform(post("/v1/payments/payees").with(customer("C-1002")).header("Idempotency-Key", "pa-2")
                        .contentType(MediaType.APPLICATION_JSON).content(DBS))
                .andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("STEP_UP_REQUIRED"));
        verify(directory, never()).add(anyString(), anyString(), anyString(), anyString(), any());
    }

    @Test
    void aProxyIsNameCheckedOnTheValueBeingSavedBeforeAnythingIsStored() throws Exception {
        var expected = new NewPayee("Ben", null, null, "PAYNOW_MOBILE", "+6587654321");
        when(directory.add("bank-a", "C-1003", "pa-3", TOKEN, expected))
                .thenReturn(new Payee("pye_2", "C-1003", "Ben", null, null, "PAYNOW_MOBILE", "+6587654321", true, T, true));
        mvc.perform(post("/v1/payments/payees").with(customer("C-1003")).header("Idempotency-Key", "pa-3").header("X-Step-Up-Token", TOKEN)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Ben\",\"proxyType\":\"PAYNOW_MOBILE\",\"proxyValue\":\"+6587654321\"}"))
                .andExpect(status().isCreated());
        verify(payments).createLookup("bank-a", "C-1003", "payee-add:pa-3", "PAYNOW_MOBILE", "+6587654321", null);
    }

    @Test
    void aProxyThatIsNotRegisteredIsNotSaved() throws Exception {
        when(payments.createLookup(eq("bank-a"), eq("C-1004"), anyString(), eq("PAYNOW_MOBILE"), eq("+6500000000"), isNull()))
                .thenThrow(new PaymentProcess.Refused(422, "PROXY_NOT_FOUND", "This is not registered with PayNow. Check the number.", null));
        mvc.perform(post("/v1/payments/payees").with(customer("C-1004")).header("Idempotency-Key", "pa-4").header("X-Step-Up-Token", TOKEN)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Nobody\",\"proxyType\":\"PAYNOW_MOBILE\",\"proxyValue\":\"+6500000000\"}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("PROXY_NOT_FOUND"));
        verify(directory, never()).add(anyString(), anyString(), anyString(), anyString(), any());
    }

    @Test
    void aStepUpTheCustomerServiceRefusesIsPassedOnPlainly() throws Exception {
        when(directory.rename("bank-a", "C-1005", "pr-1", TOKEN, "pye_1", "Rohan (rent)"))
                .thenThrow(new PaymentProcess.Refused(422, "STEP_UP_INVALID", "That confirmation does not match this change. Confirm it's you again.", null));
        mvc.perform(patch("/v1/payments/payees/pye_1").with(customer("C-1005")).header("Idempotency-Key", "pr-1").header("X-Step-Up-Token", TOKEN)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Rohan (rent)\"}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("STEP_UP_INVALID"));
    }

    @Test
    void renameAndDeleteAnswerThePayeeAndAnotherCustomersPayeeIsTheSame404() throws Exception {
        when(directory.rename("bank-a", "C-1006", "pr-2", TOKEN, "pye_1", "Rohan (rent)"))
                .thenReturn(new Payee("pye_1", "C-1006", "Rohan (rent)", "0123456789", "DBSSSGSG", null, null, true, T, false));
        mvc.perform(patch("/v1/payments/payees/pye_1").with(customer("C-1006")).header("Idempotency-Key", "pr-2").header("X-Step-Up-Token", TOKEN)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Rohan (rent)\"}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.name").value("Rohan (rent)"))
                .andExpect(jsonPath("$.newPayee").value(false));

        when(directory.delete("bank-a", "C-1006", "pd-1", TOKEN, "pye_1")).thenReturn(rohan("C-1006"));
        mvc.perform(delete("/v1/payments/payees/pye_1").with(customer("C-1006")).header("Idempotency-Key", "pd-1").header("X-Step-Up-Token", TOKEN))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC));

        // The customer service says 404 for an unknown id and for another customer's id alike; and if it ever answered with a foreign payee, the BFF refuses it.
        when(directory.delete("bank-a", "C-1006", "pd-2", TOKEN, "pye_x")).thenReturn(rohan("C-2002"));
        when(directory.delete("bank-a", "C-1006", "pd-3", TOKEN, "pye_none"))
                .thenThrow(new PaymentProcess.Refused(404, "PAYEE_NOT_FOUND", "There is no such payee in your list.", null));
        String foreign = mvc.perform(delete("/v1/payments/payees/pye_x").with(customer("C-1006")).header("Idempotency-Key", "pd-2").header("X-Step-Up-Token", TOKEN))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC)).andReturn().getResponse().getContentAsString();
        String unknown = mvc.perform(delete("/v1/payments/payees/pye_none").with(customer("C-1006")).header("Idempotency-Key", "pd-3").header("X-Step-Up-Token", TOKEN))
                .andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();
        assertThat(foreign.replace("pye_x", "ID").replaceAll("\"correlationId\":\"[^\"]*\"", ""))
                .isEqualTo(unknown.replace("pye_none", "ID").replaceAll("\"correlationId\":\"[^\"]*\"", ""));
    }

    @Test
    void aCustomerWhoKeepsTryingTokensIsSlowedDown() throws Exception {
        when(directory.delete(anyString(), eq("C-3003"), anyString(), anyString(), anyString()))
                .thenThrow(new PaymentProcess.Refused(422, "STEP_UP_INVALID", "That confirmation does not match this change. Confirm it's you again.", null));
        int refused = 0;
        for (int i = 0; i < 8; i++) {
            int s = mvc.perform(delete("/v1/payments/payees/pye_1").with(customer("C-3003")).header("Idempotency-Key", "g-" + i)
                    .header("X-Step-Up-Token", "guess-" + i)).andReturn().getResponse().getStatus();
            if (s == 429) {
                refused++;
            }
        }
        assertThat(refused).isGreaterThanOrEqualTo(1);
        // Another customer is not slowed down by it.
        when(directory.delete("bank-a", "C-4004", "g-ok", TOKEN, "pye_1")).thenReturn(rohan("C-4004"));
        mvc.perform(delete("/v1/payments/payees/pye_1").with(customer("C-4004")).header("Idempotency-Key", "g-ok").header("X-Step-Up-Token", TOKEN))
                .andExpect(status().isOk());
    }
}
