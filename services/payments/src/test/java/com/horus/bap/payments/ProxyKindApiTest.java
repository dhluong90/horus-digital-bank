package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.payments.application.port.out.CoreHolds;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.PaymentHub.ProxyFound;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

/**
 * The PayNow kinds a payment type takes (#695). The bank profile gives Family allowance a mobile number only; the service holds the
 * same rule, so an NRIC, a UEN or a scanned QR is refused with 422 when the order is created, before anything is held or sent.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false",
        "payments.v2.payment-types.TEST_LISTED.service-level=INSTANT", "payments.v2.payment-types.TEST_LISTED.proxy-methods=PAYNOW_MOBILE"})
@AutoConfigureMockMvc
class ProxyKindApiTest {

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
    static final String MOBILE = "+6591234567";
    static final String NRIC = "S1234567D";
    static final String UEN = "201912345K";
    static final String CODE = "PROXY_KIND_NOT_ALLOWED";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired ObjectMapper json;
    @MockitoBean PaymentHub hub;
    @MockitoBean CoreHolds holds;

    @BeforeEach
    void clean() {
        jdbc.sql("TRUNCATE pay_order, pay_idempotency, pay_outbox, pay_hub_inbox, pay_proxy_lookup, pay_proxy_lookup_budget").update();
        for (String[] kind : new String[][] {{"MOBILE", MOBILE}, {"NRIC", NRIC}, {"UEN", UEN}}) {
            when(hub.lookupProxy("bank-a", kind[0], kind[1])).thenReturn(new ProxyFound("HUB-" + kind[0], "TAN W** M***", "DBSSSGSG",
                    Instant.now().plus(10, ChronoUnit.MINUTES)));
        }
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor service() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.write"),
                new SimpleGrantedAuthority("SCOPE_svc:payments.read"));
    }

    private String lookup(String method, String value) throws Exception {
        String r = mvc.perform(post("/api/v1/proxy-lookups").with(service()).header("Idempotency-Key", "r-" + method)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"partyId\":\"C-1001\",\"method\":\"%s\",\"value\":\"%s\"}".formatted(method, value)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(r).get("lookupId").asText();
    }

    private ResultActions order(String paymentType, String method, String value, String lookupId) throws Exception {
        return order(paymentType, method, value, lookupId, "");
    }

    private ResultActions order(String paymentType, String method, String value, String lookupId, String extra) throws Exception {
        String body = """
                {"paymentId":"%s","paymentType":"%s","partyId":"C-1001",
                 "debtorAccount":{"accountId":"acc_01JD00000000000000000000A1","name":"Tan Wei Ming"},
                 "amount":{"currency":"SGD","amountMinor":5000},
                 "creditor":{"kind":"PROXY","method":"%s","value":"%s","proxyLookupId":"%s"},
                 "remittance":{"unstructured":"Allowance"},
                 "uetr":"7c9e6679-7425-40de-944b-e07fc1f90ae7","endToEndId":"%s"%s}"""
                .formatted(P1, paymentType, method, value, lookupId, E2E, extra);
        return mvc.perform(post("/api/v2/payment-orders").with(service()).header("Idempotency-Key", "c-" + method)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private int orders() {
        return jdbc.sql("SELECT count(*) FROM pay_order").query(Integer.class).single();
    }

    @Test
    void familyAllowanceTakesAMobileNumber() throws Exception {
        order("SG_FAMILY_ALLOWANCE", "PAYNOW_MOBILE", MOBILE, lookup("PAYNOW_MOBILE", MOBILE)).andExpect(status().isCreated());
    }

    @Test
    void familyAllowanceRefusesAnNricNameCheckAndCreatesNothing() throws Exception {
        order("SG_FAMILY_ALLOWANCE", "PAYNOW_NRIC", NRIC, lookup("PAYNOW_NRIC", NRIC)).andExpect(status().isUnprocessableEntity())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value(CODE));
        assertThat(orders()).isZero();
        verify(holds, never()).place(any(), any(), any(), any(), any());
    }

    @Test
    void familyAllowanceRefusesAUenNameCheckAndCreatesNothing() throws Exception {
        order("SG_FAMILY_ALLOWANCE", "PAYNOW_UEN", UEN, lookup("PAYNOW_UEN", UEN)).andExpect(status().isUnprocessableEntity())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value(CODE));
        assertThat(orders()).isZero();
    }

    @Test
    void theRefusalNamesNeitherTheNumberNorTheName() throws Exception {
        String body = order("SG_FAMILY_ALLOWANCE", "PAYNOW_NRIC", NRIC, lookup("PAYNOW_NRIC", NRIC)).andReturn().getResponse()
                .getContentAsString();
        assertThat(body).doesNotContain(NRIC, "TAN W");
    }

    /** A payment for a later day or a repeat is refused when it is set up, not when the first payment falls due. */
    @Test
    void aLaterDatedOrRepeatedPaymentIsRefusedAtSetup() throws Exception {
        String later = ",\"requestedExecutionDate\":\"" + java.time.LocalDate.now().plusDays(3) + "\"";
        order("SG_FAMILY_ALLOWANCE", "PAYNOW_NRIC", NRIC, lookup("PAYNOW_NRIC", NRIC), later).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value(CODE));
        String monthly = later + ",\"schedule\":{\"recurrence\":{\"frequency\":\"MONTHLY\",\"interval\":1,\"count\":3,"
                + "\"businessDayRule\":\"FOLLOWING\"}}";
        order("SG_FAMILY_ALLOWANCE", "PAYNOW_UEN", UEN, lookup("PAYNOW_UEN", UEN), monthly).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value(CODE));
        assertThat(orders()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM pay_standing_instruction").query(Integer.class).single()).isZero();
    }

    /** A type with no list of kinds takes no PayNow payee; it does not fall back to taking every kind. */
    @Test
    void aTypeWithNoListOfKindsTakesNoPayNowPayee() throws Exception {
        String id = lookup("PAYNOW_MOBILE", MOBILE);
        order("SG_FAST", "PAYNOW_MOBILE", MOBILE, id).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value(CODE));
        order("SG_FAST_ACCOUNT", "PAYNOW_MOBILE", MOBILE, id).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value(CODE));
        order("INTERNAL_TRANSFER", "PAYNOW_MOBILE", MOBILE, id).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value(CODE));
        assertThat(orders()).isZero();
    }

    /** The kind comes from the stored name check; a recorded lookup has none, so the request cannot supply it. */
    @Test
    void aRecordedLookupCannotTakeItsKindFromTheRequest() throws Exception {
        String recorded = json.readTree(mvc.perform(post("/api/v1/proxy-lookups")
                        .with(jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.write"),
                                new SimpleGrantedAuthority("SCOPE_svc:payments.proxy-record")))
                        .header("Idempotency-Key", "rec1").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"partyId":"C-1001","proxyType":"NRIC","proxyValue":"%s","bankCode":"DBSSSGSG",
                                 "accountNumber":"7171998877","payeeNameMasked":"TAN W** M***"}""".formatted(NRIC)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).get("lookupId").asText();
        order("TEST_LISTED", "PAYNOW_MOBILE", NRIC, recorded).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value(CODE));
        assertThat(orders()).isZero();
    }

    @Test
    void personToPersonStillTakesEveryKind() throws Exception {
        order("SG_P2P", "PAYNOW_NRIC", NRIC, lookup("PAYNOW_NRIC", NRIC)).andExpect(status().isCreated());
    }

    @Test
    void aScannedQrIsRefusedForATypeThatDoesNotListIt() throws Exception {
        when(hub.lookupProxy("bank-a", "UEN", UEN)).thenReturn(new ProxyFound("HUB-UEN", "KOPI C***** P** L**", "DBSSSGSG",
                Instant.now().plus(10, ChronoUnit.MINUTES)));
        String payload = qr(UEN);
        String r = mvc.perform(post("/api/v1/proxy-lookups").with(service()).header("Idempotency-Key", "qr1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"partyId\":\"C-1001\",\"method\":\"SGQR\",\"qrPayload\":\"%s\"}".formatted(payload)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String id = json.readTree(r).get("lookupId").asText();
        String body = """
                {"paymentId":"%s","paymentType":"SG_FAMILY_ALLOWANCE","partyId":"C-1001",
                 "debtorAccount":{"accountId":"acc_01JD00000000000000000000A1","name":"Tan Wei Ming"},
                 "amount":{"currency":"SGD","amountMinor":5000},
                 "creditor":{"kind":"PROXY","method":"SGQR","qrPayload":"%s","proxyLookupId":"%s"},
                 "remittance":{"unstructured":"Allowance"},
                 "uetr":"7c9e6679-7425-40de-944b-e07fc1f90ae7","endToEndId":"%s"}"""
                .formatted(P1, payload, id, E2E);
        mvc.perform(post("/api/v2/payment-orders").with(service()).header("Idempotency-Key", "qr2")
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value(CODE));
        assertThat(orders()).isZero();
    }

    private static String tlv(String tag, String value) {
        return tag + String.format("%02d", value.length()) + value;
    }

    private static String qr(String uen) {
        String account = tlv("00", "SG.PAYNOW") + tlv("01", "2") + tlv("02", uen) + tlv("03", "1");
        String head = tlv("00", "01") + tlv("01", "11") + tlv("26", account) + tlv("52", "0000") + tlv("53", "702") + tlv("58", "SG")
                + tlv("59", "KOPI CORNER PTE LTD") + tlv("60", "Singapore") + "6304";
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
}
