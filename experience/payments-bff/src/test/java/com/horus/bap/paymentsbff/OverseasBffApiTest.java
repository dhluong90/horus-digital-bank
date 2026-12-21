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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.session.SessionStore;
import com.horus.bap.paymentsbff.application.port.out.OverseasGateway;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Refused;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** M6: Satish Kumar (C-1001) asks for a rate on USD 1,000 and follows the payment. The customer is the session's whatever the body says. */
@SpringBootTest(properties = {"spring.kafka.listener.auto-startup=false"})
@AutoConfigureMockMvc
class OverseasBffApiTest {

    static final String SPEC = "api/openapi.yaml";
    static final String PMT = "pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA";
    static final ObjectMapper JSON = new ObjectMapper();

    @Autowired MockMvc mvc;
    @MockitoBean OverseasGateway overseas;
    @MockitoBean SessionStore store;
    @MockitoBean JwtDecoder decoder;

    static RequestPostProcessor satish() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1001"))
                .authorities(new SimpleGrantedAuthority("SCOPE_payments:write"), new SimpleGrantedAuthority("SCOPE_payments:read"));
    }

    static JsonNode node(String json) {
        return JSON.readTree(json);
    }

    @Test
    void theQuoteIsAskedForTheSessionsCustomerAndNeverCached() throws Exception {
        when(overseas.quote(eq("bank-a"), eq("C-1001"), any())).thenReturn(node("""
                {"quoteId":"fxq-1","paymentType":"SG_SWIFT_OUT","country":"US","creditAmount":{"currency":"USD","amountMinor":100000},
                 "convertedAmount":{"currency":"SGD","amountMinor":134120},"rate":"1.3412",
                 "feeOptions":[{"chargeBearer":"OUR","fee":{"currency":"SGD","amountMinor":3500},"total":{"currency":"SGD","amountMinor":137620},"estimate":false}],
                 "quotedAt":"2026-12-21T01:00:00Z","expiresAt":"2026-12-21T01:01:00Z"}"""));

        mvc.perform(post("/v1/payments/fx-quotes").with(satish()).contentType(MediaType.APPLICATION_JSON).content("""
                        {"paymentType":"SG_SWIFT_OUT","debtorAccount":{"accountId":"acc_1"},"country":"US",
                         "creditAmount":{"currency":"USD","amountMinor":100000}}"""))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.quoteId").value("fxq-1"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Cache-Control", "no-store"));

        @SuppressWarnings("unchecked") ArgumentCaptor<Map<String, Object>> body = ArgumentCaptor.forClass(Map.class);
        verify(overseas).quote(eq("bank-a"), eq("C-1001"), body.capture());
        org.assertj.core.api.Assertions.assertThat(body.getValue()).doesNotContainKeys("partyId", "tenantId");
    }

    @Test
    void aQuoteWithNoAmountNeverReachesPayments() throws Exception {
        mvc.perform(post("/v1/payments/fx-quotes").with(satish()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"paymentType\":\"SG_SWIFT_OUT\",\"country\":\"US\"}"))
                .andExpect(status().isUnprocessableContent());
        verify(overseas, never()).quote(any(), any(), any());
    }

    @Test
    void aRefusalOfPaymentsIsPassedOnAsItIs() throws Exception {
        when(overseas.quote(any(), any(), any())).thenThrow(new Refused(422, "CORRIDOR_CAP_EXCEEDED", "The limit for India is S$1,000.00 a payment."));
        mvc.perform(post("/v1/payments/fx-quotes").with(satish()).contentType(MediaType.APPLICATION_JSON).content("""
                        {"paymentType":"SG_XB_PAYNOW","debtorAccount":{"accountId":"acc_1"},"country":"IN",
                         "creditAmount":{"currency":"INR","amountMinor":9999999}}"""))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("CORRIDOR_CAP_EXCEEDED"));
    }

    @Test
    void theTrackingIsTheSessionCustomersOwnAndAnotherCustomersIs404() throws Exception {
        when(overseas.tracking("bank-a", "C-1001", PMT)).thenReturn(node("""
                {"paymentId":"%s","status":"SENT","late":false,
                 "steps":[{"step":"SENT","sequence":1,"title":"Sent","line":"Your bank has sent the payment.","trackedAt":"2026-12-21T01:00:00Z"}]}"""
                .formatted(PMT)));
        mvc.perform(get("/v1/payments/" + PMT + "/tracking").with(satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.steps[0].title").value("Sent"));

        when(overseas.tracking("bank-a", "C-1001", "pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFB")).thenThrow(new Refused(404, "PAYMENT_NOT_FOUND", "No such payment."));
        mvc.perform(get("/v1/payments/pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFB/tracking").with(satish())).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PAYMENT_NOT_FOUND"));
    }

    @Test
    void theCorridorsArePassedOn() throws Exception {
        when(overseas.corridors("bank-a", "C-1001")).thenReturn(node("""
                {"data":[{"country":"IN","name":"India","currency":"INR","routes":[{"route":"PAYNOW_XB","cap":{"currency":"SGD","amountMinor":100000},
                 "purposeRequired":false,"purposes":[],"beneficiaryFields":[],"identifierMethods":["XB_PROXY","XB_VPA"]}]}]}"""));
        mvc.perform(get("/v1/payments/overseas/corridors").with(satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data[0].routes[0].identifierMethods[1]").value("XB_VPA"));
    }
}
