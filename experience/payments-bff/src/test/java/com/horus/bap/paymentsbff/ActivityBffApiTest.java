package com.horus.bap.paymentsbff;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.session.SessionStore;
import com.horus.bap.paymentsbff.application.port.out.ActivityGateway;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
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
import tools.jackson.databind.ObjectMapper;

/** Alerts, recall, activity and receipts (#318 to #322): the session names the customer, the wording is added here, nothing is cached. */
@SpringBootTest(properties = {"spring.kafka.listener.auto-startup=false"})
@AutoConfigureMockMvc
class ActivityBffApiTest {

    static final String SPEC = "api/openapi.yaml";
    static final ObjectMapper JSON = new ObjectMapper();

    @Autowired MockMvc mvc;
    @MockitoBean ActivityGateway payments;
    @MockitoBean PaymentProcess process;
    @MockitoBean SessionStore store;
    @MockitoBean JwtDecoder decoder;

    static RequestPostProcessor customer(String id) {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", id))
                .authorities(new SimpleGrantedAuthority("SCOPE_payments:write"), new SimpleGrantedAuthority("SCOPE_payments:read"));
    }

    @Test
    void aPaymentOnTheActivityPageCarriesTheBankWordsForItsState() throws Exception {
        when(payments.activity("bank-a", "C-1001", "100-200001-1", null, null)).thenReturn(JSON.readTree(
                "{\"data\":[{\"entry\":{\"reference\":\"E1\"},\"payment\":{\"paymentId\":\"pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA\",\"status\":\"PENDING\",\"pending\":true}}],"
                        + "\"inProgress\":[{\"paymentId\":\"pmt_2\",\"status\":\"COMPLETED\"}]}"));
        mvc.perform(get("/v1/payments/accounts/100-200001-1/activity").with(customer("C-1001")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data[0].payment.progress.headline").isNotEmpty())
                .andExpect(jsonPath("$.data[0].payment.progress.detail").isNotEmpty())
                .andExpect(jsonPath("$.inProgress[0].progress.headline").isNotEmpty());
    }

    /** #752: every payment that was not sent reads the same, whatever its state inside the bank. */
    @Test
    void aPaymentThatWasNotSentReadsNotSentAndNothingMore() throws Exception {
        when(payments.activity("bank-a", "C-1001", "100-200001-1", null, null)).thenReturn(JSON.readTree(
                "{\"data\":[],\"hasNext\":false,\"notSent\":[" + java.util.stream.Stream.of("REJECTED", "BLOCKED", "FAILED")
                        .map(s -> "{\"at\":\"2026-12-28T02:00:00Z\",\"payment\":{\"paymentId\":\"pmt_1\",\"status\":\"" + s + "\"}}")
                        .collect(java.util.stream.Collectors.joining(",")) + "]}"));
        var result = mvc.perform(get("/v1/payments/accounts/100-200001-1/activity").with(customer("C-1001")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC));
        for (int i = 0; i < 3; i++) {
            result.andExpect(jsonPath("$.notSent[" + i + "].payment.progress.headline").value("Not sent"))
                    .andExpect(jsonPath("$.notSent[" + i + "].payment.progress.detail").value("The payment was not sent and no money moved."));
        }
    }

    /** #682: Activity and the receipt name a type the bank added by the bank's own name; a type the app knows gets none. */
    @Test
    void aPaymentOfATypeAddedByConfigurationCarriesTheBanksName() throws Exception {
        String allowance = "{\"paymentId\":\"pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA\",\"paymentType\":\"SG_FAMILY_ALLOWANCE\",\"status\":\"SETTLED\"}";
        when(payments.activity("bank-a", "C-1001", "100-200001-1", null, null)).thenReturn(JSON.readTree(
                "{\"data\":[{\"entry\":{\"reference\":\"E1\"},\"payment\":" + allowance + "}],"
                        + "\"inProgress\":[{\"paymentId\":\"pmt_2\",\"paymentType\":\"SG_P2P\",\"status\":\"ROUTED\"}]}"));
        mvc.perform(get("/v1/payments/accounts/100-200001-1/activity").with(customer("C-1001")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data[0].payment.paymentTypeName").value("Family allowance"))
                .andExpect(jsonPath("$.inProgress[0].paymentTypeName").doesNotExist());

        when(payments.receipt("bank-a", "C-1001", "pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA", null)).thenReturn(JSON.readTree("{\"payment\":" + allowance + "}"));
        mvc.perform(get("/v1/payments/pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA/receipt").with(customer("C-1001")).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.payment.paymentTypeName").value("Family allowance"));
    }

    @Test
    void aRecallIsAskedForTheSessionCustomerAndNeverBodyIds() throws Exception {
        when(payments.requestRecall("bank-a", "C-1002", "k-1", "pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA", "DUPLICATE", null, null, null))
                .thenReturn(JSON.readTree("{\"recallId\":\"rcl_1\",\"status\":\"REQUESTED\"}"));
        mvc.perform(post("/v1/payments/pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA/recall").with(customer("C-1002")).header("Idempotency-Key", "k-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"DUPLICATE\",\"customerId\":\"C-1001\",\"tenantId\":\"bank-b\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("REQUESTED"));
        verify(payments, never()).requestRecall(any(), org.mockito.ArgumentMatchers.eq("C-1001"), any(), any(), any(), any(), any(), any());
    }

    @Test
    void theStepUpTokenAndTheDeviceOfTheTokenReachPaymentsAndTheDeviceOfTheBodyDoesNot() throws Exception {
        when(payments.requestRecall("bank-a", "C-1001", "k-3", "pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA", "MISTAKE", null, "stp-77", "dev-iphone-1"))
                .thenReturn(JSON.readTree("{\"recallId\":\"rcl_2\",\"status\":\"REQUESTED\"}"));
        mvc.perform(post("/v1/payments/pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA/recall")
                        .with(jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1001").claim("device_id", "dev-iphone-1"))
                                .authorities(new SimpleGrantedAuthority("SCOPE_payments:write")))
                        .header("Idempotency-Key", "k-3").header("X-Device-Id", "dev-old").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"MISTAKE\",\"stepUpToken\":\"stp-77\"}"))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC));
    }

    @Test
    void theRecallReasonsAreThePaymentsListNotACopy() throws Exception {
        when(payments.recallReasons("bank-a", "C-1001")).thenReturn(JSON.readTree(
                "{\"data\":[{\"code\":\"MISTAKE\",\"label\":\"I sent it by mistake\"}],\"maxEvidenceLength\":105,\"windowDays\":30}"));
        mvc.perform(get("/v1/payments/recall-reasons").with(customer("C-1001"))).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data[0].code").value("MISTAKE")).andExpect(header().string("Cache-Control", "no-store"));
    }

    @Test
    void aBadRecallReasonIsRefusedWithoutCallingPayments() throws Exception {
        mvc.perform(post("/v1/payments/pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA/recall").with(customer("C-1001")).header("Idempotency-Key", "k-2")
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"drop table\"}")).andExpect(status().isUnprocessableContent());
        verifyNoInteractions(payments);
    }

    @Test
    void theReceiptIsAlsoAvailableAsPlainText() throws Exception {
        when(payments.receipt("bank-a", "C-1001", "pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA", null)).thenReturn(JSON.readTree(
                "{\"payment\":{\"paymentId\":\"pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA\",\"reference\":\"Rent\",\"status\":\"COMPLETED\","
                        + "\"amount\":{\"currency\":\"SGD\",\"amountMinor\":12050},\"payeeName\":\"T*** W***\"},\"hubReference\":\"H-9\"}"));
        mvc.perform(get("/v1/payments/pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA/receipt").with(customer("C-1001")).accept(MediaType.TEXT_PLAIN))
                .andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("Amount: SGD 120.50")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("To: T*** W***")));
    }

    @Test
    void aBadLimitOrIdIsRefused() throws Exception {
        mvc.perform(get("/v1/payments/alerts?limit=500").with(customer("C-1001"))).andExpect(status().isUnprocessableContent());
        mvc.perform(get("/v1/payments/accounts/a%20b/activity").with(customer("C-1001"))).andExpect(status().is4xxClientError());
        verifyNoInteractions(payments);
    }

    @Test
    void noTokenIsRefused() throws Exception {
        mvc.perform(get("/v1/payments/alerts")).andExpect(status().isUnauthorized());
        when(payments.alerts("bank-a", "C-1001", null, null)).thenReturn(JSON.readTree("{\"data\":[]}"));
        mvc.perform(get("/v1/payments/alerts").with(customer("C-1001"))).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC));
    }
}
