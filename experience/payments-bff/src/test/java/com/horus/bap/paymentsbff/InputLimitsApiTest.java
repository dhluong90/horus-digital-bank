package com.horus.bap.paymentsbff;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.session.SessionStore;
import com.horus.bap.paymentsbff.application.port.out.PayeeDirectory;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.application.port.out.PaymentsGateway;
import com.horus.bap.paymentsbff.domain.model.ProxyLookup;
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
 * #400: what the app may send is bounded before a downstream service sees it, and a customer id sent by the app is never used.
 * Satish (C-1001) signs in with his own token; the BFF acts for him, nobody else.
 */
@SpringBootTest(properties = {"spring.kafka.listener.auto-startup=false"})
@AutoConfigureMockMvc
class InputLimitsApiTest {

    static final String LOOKUP = "{\"method\":\"PAYNOW_MOBILE\",\"value\":\"+6587654321\"}";
    static final String PXL = "pxl_01JZ9K3Q7M8T3V5R4N6P2B1CFA";

    @Autowired MockMvc mvc;
    @MockitoBean PaymentsGateway payments;
    @MockitoBean PayeeDirectory directory;
    @MockitoBean PaymentProcess process;
    @MockitoBean SessionStore store;
    @MockitoBean JwtDecoder decoder;

    static RequestPostProcessor satish() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1001"))
                .authorities(new SimpleGrantedAuthority("SCOPE_payments:write"), new SimpleGrantedAuthority("SCOPE_payments:read"));
    }

    @Test
    void aCustomerIdSentByTheAppIsIgnoredAndTheTokensCustomerIsUsed() throws Exception {
        when(payments.createLookup(eq("bank-a"), eq("C-1001"), eq("k1"), eq("PAYNOW_MOBILE"), eq("+6587654321"), isNull()))
                .thenReturn(new ProxyLookup(PXL, "PAYNOW_MOBILE", "MOBILE", "+65 ****4321", "BEN L*M", false, "PENDING", null,
                        Instant.parse("2026-12-10T09:15:00Z"), Instant.parse("2026-12-10T09:12:00Z"), null, "C-1001"));
        mvc.perform(post("/v1/payments/proxy-lookups").with(satish()).header("Idempotency-Key", "k1").header("X-Customer-Id", "C-9999")
                        .contentType(MediaType.APPLICATION_JSON).content(LOOKUP))
                .andExpect(status().isOk());
        verify(payments).createLookup("bank-a", "C-1001", "k1", "PAYNOW_MOBILE", "+6587654321", null);
    }

    @Test
    void aTenantHeaderOfAnotherTenantFromTheAppIsRefused() throws Exception {
        mvc.perform(post("/v1/payments/proxy-lookups").with(satish()).header("Idempotency-Key", "k2").header("X-Tenant-Id", "bank-z")
                        .contentType(MediaType.APPLICATION_JSON).content(LOOKUP))
                .andExpect(status().isForbidden());
        verifyNoInteractions(payments);
    }

    @Test
    void anIdempotencyKeyOverSixtyFourCharactersOrWithOddCharactersIsRefused() throws Exception {
        for (String key : List.of("k".repeat(65), "has space", "semi;colon", "slash/key", "quote\"key", "tab\tkey", "ключ")) {
            mvc.perform(post("/v1/payments/proxy-lookups").with(satish()).header("Idempotency-Key", key)
                            .contentType(MediaType.APPLICATION_JSON).content(LOOKUP))
                    .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        }
        verifyNoInteractions(payments);
    }

    @Test
    void aSixtyFourCharacterKeyOfTheAllowedCharactersIsAccepted() throws Exception {
        // letters, digits, dot, colon, underscore and hyphen; exactly 64 characters
        String key = "abc.DEF:123_x-".repeat(4) + "abcdefgh";
        when(payments.createLookup(any(), any(), eq(key), any(), any(), any())).thenReturn(
                new ProxyLookup(PXL, "PAYNOW_MOBILE", "MOBILE", "+65 ****4321", "BEN L*M", false, "PENDING", null,
                        Instant.parse("2026-12-10T09:15:00Z"), Instant.parse("2026-12-10T09:12:00Z"), null, "C-1001"));
        mvc.perform(post("/v1/payments/proxy-lookups").with(satish()).header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(LOOKUP))
                .andExpect(status().isOk());
    }

    @Test
    void aLookupIdOrPayeeIdThatIsNotAnIdIsRefusedBeforeAnyDownstreamCall() throws Exception {
        for (String bad : List.of("pxl_short", "pxl_..", "pxl_01JZ9K3Q7M8T3V5R4N6P2B1CFAx", "PXL_01JZ9K3Q7M8T3V5R4N6P2B1CFA")) {
            mvc.perform(post("/v1/payments/proxy-lookups/" + bad + ":confirm").with(satish()).header("Idempotency-Key", "k3"))
                    .andExpect(status().isUnprocessableEntity());
        }
        for (String bad : List.of("x", "pye_", "pye_a.b", "pye_" + "A".repeat(65))) {
            mvc.perform(delete("/v1/payments/payees/" + bad).with(satish()).header("Idempotency-Key", "k4")
                            .header("X-Step-Up-Token", "sut_x"))
                    .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.violations[0].field").value("payeeId"));
        }
        verifyNoInteractions(payments);
        verifyNoInteractions(directory);
    }

    @Test
    void aCreditorAccountOverTheContractLengthsIsRefused() throws Exception {
        String base = "{\"type\":\"SG_FAST_ACCOUNT\",\"fromAccountId\":\"100-200001-1\",\"creditorAccount\":{\"accountNumber\":\"%s\","
                + "\"bankCode\":\"%s\",\"name\":\"%s\"},\"amount\":{\"currency\":\"SGD\",\"amountMinor\":12000}}";
        for (String body : List.of(base.formatted("1".repeat(35), "DBSSSGSG", "Lim Mei Ling"), base.formatted("0123456789", "D".repeat(12), "Lim Mei Ling"),
                base.formatted("0123456789", "DBSSSGSG", "N".repeat(141)))) {
            mvc.perform(post("/v1/payments").with(satish()).header("Idempotency-Key", "k5").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.violations[0].field").value("creditorAccount"));
        }
        verifyNoInteractions(process);
    }
}
