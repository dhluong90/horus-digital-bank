package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.payments.application.port.out.CoreHolds;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.PaymentHub.Acknowledged;
import com.horus.bap.payments.application.port.out.PaymentHub.Instruction;
import com.horus.bap.payments.application.port.out.PaymentHub.ProxyFound;
import com.horus.bap.payments.domain.model.v2.HubStatus;
import com.horus.bap.payments.domain.model.v2.HubUpdate;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

/**
 * Scan to pay (#293) against a real PostgreSQL and the OpenAPI contract, with the hub replaced: a scanned SGQR becomes a normal
 * proxy lookup, the order must carry what the QR fixes, and a refused QR never costs a hub lookup.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false"})
@AutoConfigureMockMvc
class ScanToPayApiTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=payments");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @TestConfiguration
    static class Security {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("tests use the jwt() post processor");
            };
        }
    }

    static final String SPEC = "api/openapi.yaml";
    static final String P1 = "pmt_01JD00000000000000000000X1";
    static final String E2E = "E2E01JD00000000000000000000X1";
    static final String UEN = "201912345K";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired ObjectMapper json;
    @MockitoBean PaymentHub hub;
    @MockitoBean CoreHolds holds;

    @BeforeEach
    void clean() {
        jdbc.sql("TRUNCATE pay_order, pay_idempotency, pay_outbox, pay_hub_inbox, pay_proxy_lookup, pay_proxy_lookup_budget").update();
    }

    static RequestPostProcessor service() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payments.write"), new SimpleGrantedAuthority("SCOPE_svc:payments.read"));
    }

    private static String tlv(String tag, String value) {
        return tag + String.format("%02d", value.length()) + value;
    }

    private static String signed(String body) {
        String head = body + "6304";
        int crc = 0xFFFF;
        for (byte b : head.getBytes(java.nio.charset.StandardCharsets.US_ASCII)) {
            crc ^= (b & 0xFF) << 8;
            for (int bit = 0; bit < 8; bit++) {
                crc = (crc & 0x8000) != 0 ? (crc << 1) ^ 0x1021 : crc << 1;
                crc &= 0xFFFF;
            }
        }
        return head + String.format("%04X", crc);
    }

    /** Kopi Corner's counter QR. A null amount is a static QR; a null expiry never expires. */
    private static String qr(String proxyTypeCode, String proxy, String expiry, String amount) {
        String account = tlv("00", "SG.PAYNOW") + tlv("01", proxyTypeCode) + tlv("02", proxy) + tlv("03", amount == null ? "1" : "0")
                + (expiry == null ? "" : tlv("04", expiry));
        return signed(tlv("00", "01") + tlv("01", amount == null ? "11" : "12") + tlv("26", account) + tlv("52", "0000")
                + tlv("53", "702") + (amount == null ? "" : tlv("54", amount)) + tlv("58", "SG") + tlv("59", "KOPI CORNER PTE LTD")
                + tlv("60", "Singapore") + (amount == null ? "" : tlv("62", tlv("01", "INV-2026-0042"))));
    }

    private void hubKnowsKopiCorner() {
        when(hub.lookupProxy("bank-a", "UEN", UEN)).thenReturn(new ProxyFound("HUB-PXL-7", "KOPI C***** P** L**", "DBSSSGSG",
                Instant.now().plus(10, ChronoUnit.MINUTES)));
    }

    private ResultActions scan(String key, String payload) throws Exception {
        return mvc.perform(post("/api/v1/proxy-lookups").with(service()).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"partyId\":\"C-1001\",\"method\":\"SGQR\",\"qrPayload\":\"%s\"}".formatted(payload)));
    }

    private String lookupId(ResultActions r) throws Exception {
        return json.readTree(r.andReturn().getResponse().getContentAsString()).get("lookupId").asText();
    }

    private ResultActions order(String key, String lookupId, String payload, long amountMinor, String reference) throws Exception {
        return order(key, "C-1001", lookupId, payload, amountMinor, reference);
    }

    private ResultActions order(String key, String partyId, String lookupId, String payload, long amountMinor, String reference) throws Exception {
        String remittance = reference == null ? "{\"unstructured\":\"Lunch\"}"
                : "{\"unstructured\":\"Lunch\",\"creditorReference\":\"" + reference + "\"}";
        String body = """
                {"paymentId":"%s","paymentType":"SG_P2P","partyId":"%s",
                 "debtorAccount":{"accountId":"acc_01JD00000000000000000000A1","name":"Tan Wei Ming"},
                 "amount":{"currency":"SGD","amountMinor":%d},
                 "creditor":{"kind":"PROXY","method":"SGQR","qrPayload":"%s","proxyLookupId":"%s"},
                 "remittance":%s,
                 "uetr":"7c9e6679-7425-40de-944b-e07fc1f90ae7","endToEndId":"%s"}"""
                .formatted(P1, partyId, amountMinor, payload, lookupId, remittance, E2E);
        return mvc.perform(post("/api/v2/payment-orders").with(service()).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(openApi().isValid(SPEC));
    }

    @Test
    void aStaticMerchantQrIsDecodedAndTheMerchantNameShownWithoutAnAmount() throws Exception {
        hubKnowsKopiCorner();
        String payload = qr("2", UEN, null, null);
        ResultActions r = scan("s1", payload).andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.method").value("SGQR"))
                .andExpect(jsonPath("$.payeeNameMasked").value("KOPI C***** P** L**"))
                .andExpect(jsonPath("$.qr.resolvedMethod").value("PAYNOW_UEN"))
                .andExpect(jsonPath("$.qr.merchantName").value("KOPI CORNER PTE LTD"))
                .andExpect(jsonPath("$.qr.amountEditable").value(true))
                .andExpect(jsonPath("$.qr.amount").doesNotExist())
                .andExpect(jsonPath("$.bankCode").doesNotExist());
        assertThat(r.andReturn().getResponse().getContentAsString()).doesNotContain(UEN, payload, "DBSSSGSG", "HUB-PXL-7");
        String id = lookupId(r);

        // The same standard order flow pays any amount the customer chooses
        order("o1", id, payload, 850, null).andExpect(status().isCreated());

        scan("s1", payload).andExpect(status().isOk()).andExpect(jsonPath("$.lookupId").value(id));
        verify(hub, times(1)).lookupProxy(anyString(), anyString(), anyString());
    }

    @Test
    void aDynamicQrCannotBePaidWithAnotherAmountOrReference() throws Exception {
        hubKnowsKopiCorner();
        String payload = qr("2", UEN, null, "12.50");
        ResultActions r = scan("s1", payload).andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.qr.amount.amountMinor").value(1250))
                .andExpect(jsonPath("$.qr.amount.currency").value("SGD"))
                .andExpect(jsonPath("$.qr.reference").value("INV-2026-0042"))
                .andExpect(jsonPath("$.qr.amountEditable").value(false));
        String id = lookupId(r);

        order("o1", id, payload, 5000, "INV-2026-0042").andExpect(status().isUnprocessableEntity())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("QR_AMOUNT_MISMATCH"));
        order("o2", id, payload, 1250, "INV-2026-9999").andExpect(status().isUnprocessableEntity())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("QR_REFERENCE_MISMATCH"));
        order("o3", id, payload, 1250, null).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("QR_REFERENCE_MISMATCH"));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_order").query(Long.class).single()).isZero();

        // The refused orders did not spend the lookup
        order("o4", id, payload, 1250, "INV-2026-0042").andExpect(status().isCreated());
    }

    @Test
    void aCustomerCannotPayWithAnotherCustomersQrLookup() throws Exception {
        // Satish (C-1001) scans Kopi Corner's QR; Lim Mei Ling (C-2002) quotes his lookupId with the same QR and amount: refused, nothing created.
        hubKnowsKopiCorner();
        String payload = qr("2", UEN, null, "12.50");
        String id = lookupId(scan("s1", payload).andExpect(status().isCreated()));

        order("o1", "C-2002", id, payload, 1250, "INV-2026-0042").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("PROXY_LOOKUP_MISMATCH"));
        order("o2", "C-1001", id, payload, 1250, "INV-2026-0042").andExpect(status().isCreated());
    }

    @Test
    void aLookupIsBoundToTheQrItWasMadeFrom() throws Exception {
        hubKnowsKopiCorner();
        String payload = qr("2", UEN, null, "12.50");
        String other = qr("2", UEN, null, "99.00");
        String id = lookupId(scan("s1", payload).andExpect(status().isCreated()));

        order("o1", id, other, 9900, "INV-2026-0042").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("PROXY_LOOKUP_MISMATCH"));
        order("o2", id, "00020101021226", 1250, null).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("QR_PAYLOAD_INVALID"));
    }

    @Test
    void anExpiredBadCrcOrUnknownTypeQrNeverReachesTheHub() throws Exception {
        scan("e1", qr("2", UEN, "20200101", null)).andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("QR_EXPIRED"));

        String tampered = qr("2", UEN, null, "12.50").replace("12.50", "02.50");
        String bad = scan("e2", tampered).andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("QR_PAYLOAD_INVALID"))
                .andExpect(jsonPath("$.violations[0].message").value("The QR code could not be read."))
                .andReturn().getResponse().getContentAsString();
        assertThat(bad).doesNotContain(UEN, "KOPI", "02.50");

        // A PayNow template with a proxy type code the decoder does not know
        scan("e3", qr("1", "S1234567D", null, null)).andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("QR_PROXY_TYPE_UNSUPPORTED"));

        // Hostile: an oversized payload, control characters and a nested-length lie
        scan("e4", "0".repeat(2000)).andExpect(status().is4xxClientError());
        scan("e5", "0002\\u0000\\u0001").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("QR_PAYLOAD_INVALID"));
        scan("e6", signed(tlv("00", "01") + "2699" + "0009SG.PAYNOW")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("QR_PAYLOAD_INVALID"));

        verify(hub, never()).lookupProxy(anyString(), anyString(), anyString());
    }

    @Test
    void aQrLookupNeverPaysWithoutItsQrPayload() throws Exception {
        hubKnowsKopiCorner();
        String payload = qr("2", UEN, null, "12.50");
        String id = lookupId(scan("s1", payload).andExpect(status().isCreated()));
        String body = """
                {"paymentId":"%s","paymentType":"SG_P2P","partyId":"C-1001",
                 "debtorAccount":{"accountId":"acc_01JD00000000000000000000A1","name":"Tan Wei Ming"},
                 "amount":{"currency":"SGD","amountMinor":5000},
                 "creditor":{"kind":"PROXY","method":"SGQR","value":"%s","proxyLookupId":"%s"},
                 "uetr":"7c9e6679-7425-40de-944b-e07fc1f90ae7","endToEndId":"%s"}""".formatted(P1, UEN, id, E2E);
        mvc.perform(post("/api/v2/payment-orders").with(service()).header("Idempotency-Key", "o1")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(openApi().isValid(SPEC))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("PROXY_LOOKUP_MISMATCH"));
    }
}
