package com.horus.bap.paymentsbff;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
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
import com.horus.bap.paymentsbff.application.port.out.CustomerLimitsGateway;
import com.horus.bap.paymentsbff.application.port.out.CustomerLimitsGateway.Changed;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway;
import com.horus.bap.paymentsbff.domain.model.CustomerLimit;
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

/** My limits routes (#300, screens 04 to 10) against the BFF OpenAPI. The payments service and iam are faked at their ports. */
@SpringBootTest(properties = {"spring.kafka.listener.auto-startup=false"})
@AutoConfigureMockMvc
class CustomerLimitsBffApiTest {

    static final String SPEC = "api/openapi.yaml";
    static final String TOKEN = "sut_AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    static final Money TWO_HUNDRED = Money.ofMinor("SGD", 20_000);

    /** Satish's PayNow limit is SGD 200.00 under a bank maximum of SGD 2,000.00, with a raise to SGD 1,000.00 waiting. */
    static final CustomerLimit WAITING = new CustomerLimit("SG_P2P", "SGD", Money.ofMinor("SGD", 200_000), TWO_HUNDRED,
            Money.ofMinor("SGD", 0), Money.ofMinor("SGD", 100_000), Instant.parse("2026-12-15T09:00:00Z"), Instant.parse("2026-12-16T09:00:00Z"));

    @Autowired MockMvc mvc;
    @MockitoBean CustomerLimitsGateway payments;
    @MockitoBean StepUpGateway iam;
    @MockitoBean PaymentProcess process;
    @MockitoBean SessionStore store;
    @MockitoBean JwtDecoder decoder;

    static RequestPostProcessor customer(String id) {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", id))
                .authorities(new SimpleGrantedAuthority("SCOPE_payments:write"), new SimpleGrantedAuthority("SCOPE_payments:read"));
    }

    private static String body(long amountMinor, String token) {
        return "{\"limit\":{\"currency\":\"SGD\",\"amountMinor\":" + amountMinor + "}"
                + (token == null ? "" : ",\"stepUpToken\":\"" + token + "\"") + "}";
    }

    @Test
    void satishSeesHisLimitTheBankMaximumAndTheRaiseThatWaits() throws Exception {
        when(payments.list("bank-a", "C-1001")).thenReturn(List.of(WAITING));
        mvc.perform(get("/v1/payments/limits").with(customer("C-1001"))).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.limits[0].limit.amountMinor").value(20_000))
                .andExpect(jsonPath("$.limits[0].bankMaximum.amountMinor").value(200_000))
                .andExpect(jsonPath("$.limits[0].pendingLimit.amountMinor").value(100_000))
                .andExpect(jsonPath("$.limits[0].pendingEffectiveAt").value("2026-12-16T09:00:00Z"));
    }

    /** #682: the limit of a type the bank added is named by the bank; the app has its own words for the others. */
    @Test
    void theLimitOfATypeAddedByConfigurationCarriesTheBanksName() throws Exception {
        CustomerLimit allowance = new CustomerLimit("SG_FAMILY_ALLOWANCE", "SGD", Money.ofMinor("SGD", 200_000), null, null, null, null, null);
        when(payments.list("bank-a", "C-1001")).thenReturn(List.of(WAITING, allowance));
        mvc.perform(get("/v1/payments/limits").with(customer("C-1001"))).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.limits[0].displayName").doesNotExist())
                .andExpect(jsonPath("$.limits[1].displayName").value("Family allowance"));

        when(payments.set("bank-a", "C-1001", "k-fa", "SG_FAMILY_ALLOWANCE", TWO_HUNDRED, null)).thenReturn(new Changed(allowance, false));
        mvc.perform(post("/v1/payments/limits/SG_FAMILY_ALLOWANCE:set").with(customer("C-1001")).header("Idempotency-Key", "k-fa")
                        .contentType(MediaType.APPLICATION_JSON).content(body(20_000, null)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.displayName").value("Family allowance"));
    }

    @Test
    void loweringSendsNoTokenAndTheCustomerIsTheSessions() throws Exception {
        CustomerLimit lowered = new CustomerLimit("SG_P2P", "SGD", null, TWO_HUNDRED, null, null, null, null);
        when(payments.set("bank-a", "C-1002", "k-1", "SG_P2P", TWO_HUNDRED, null)).thenReturn(new Changed(lowered, false));
        mvc.perform(post("/v1/payments/limits/SG_P2P:set").with(customer("C-1002")).header("Idempotency-Key", "k-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"limit\":{\"currency\":\"SGD\",\"amountMinor\":20000},\"customerId\":\"C-1001\",\"tenantId\":\"bank-b\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.limit.amountMinor").value(20_000));
        verify(payments, never()).set(any(), eq("C-1001"), any(), any(), any(), any());
        verify(payments, never()).set(eq("bank-b"), any(), any(), any(), any(), any());
    }

    @Test
    void aRaiseForwardsTheStepUpTokenAndAReplayIsMarked() throws Exception {
        Money thousand = Money.ofMinor("SGD", 100_000);
        when(payments.set("bank-a", "C-1003", "k-2", "SG_P2P", thousand, TOKEN)).thenReturn(new Changed(WAITING, true));
        mvc.perform(post("/v1/payments/limits/SG_P2P:set").with(customer("C-1003")).header("Idempotency-Key", "k-2")
                        .contentType(MediaType.APPLICATION_JSON).content(body(100_000, TOKEN)))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.pendingLimit.amountMinor").value(100_000));
    }

    @Test
    void refusalsKeepTheirCodeAndShowOnlyTheBffsFixedWording() throws Exception {
        String[][] cases = {{"LIMIT_ABOVE_BANK_MAXIMUM", "422", "That is more than the bank allows. Nothing was changed. Choose a lower limit."},
            {"LIMIT_CHANGED", "409", "Your limit changed. Open Limits to see where it stands."}};
        int n = 0;
        for (String[] c : cases) {
            String who = "C-20" + n++;
            when(payments.set(eq("bank-a"), eq(who), any(), any(), any(), any()))
                    .thenThrow(new PaymentProcess.Refused(Integer.parseInt(c[1]), c[0], "upstream words, SGD 2,000.00 bank threshold, rule R7"));
            mvc.perform(post("/v1/payments/limits/SG_P2P:set").with(customer(who)).header("Idempotency-Key", "k-" + c[0])
                            .contentType(MediaType.APPLICATION_JSON).content(body(300_000, null)))
                    .andExpect(status().is(Integer.parseInt(c[1]))).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value(c[0]))
                    .andExpect(jsonPath("$.detail").value(c[2]));
        }
    }

    @Test
    void anInvalidBodyOrTypeIsRefusedWithoutCallingPayments() throws Exception {
        for (String bad : List.of("{}", body(0, null), "{\"limit\":{\"currency\":\"sgd\",\"amountMinor\":100}}")) {
            mvc.perform(post("/v1/payments/limits/SG_P2P:set").with(customer("C-1001")).header("Idempotency-Key", "k-4")
                    .contentType(MediaType.APPLICATION_JSON).content(bad)).andExpect(status().isUnprocessableContent());
        }
        mvc.perform(post("/v1/payments/limits/..%2Fx:set").with(customer("C-1001")).header("Idempotency-Key", "k-5")
                .contentType(MediaType.APPLICATION_JSON).content(body(100, null))).andExpect(status().is4xxClientError());
        mvc.perform(post("/v1/payments/limits/lower:set").with(customer("C-1001")).header("Idempotency-Key", "k-6")
                        .contentType(MediaType.APPLICATION_JSON).content(body(100, null)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("LIMIT_TYPE_UNKNOWN"));
        verifyNoInteractions(payments);
    }

    @Test
    void keepingTheLowerLimitNeedsNoStepUp() throws Exception {
        CustomerLimit kept = new CustomerLimit("SG_P2P", "SGD", null, TWO_HUNDRED, null, null, null, null);
        when(payments.cancelRaise("bank-a", "C-1001", "k-7", "SG_P2P")).thenReturn(new Changed(kept, false));
        mvc.perform(post("/v1/payments/limits/SG_P2P:cancel-raise").with(customer("C-1001")).header("Idempotency-Key", "k-7"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.pendingLimit").doesNotExist());
        verify(payments, never()).set(any(), any(), any(), any(), any(), isNull());
    }
}
