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
 * Paying a PayNow proxy after the name check (#292), against a real PostgreSQL and the OpenAPI contract, with the hub replaced.
 * The customer sees the masked name only; the destination stays in payments, bound to the opaque lookupId, and the order routes
 * by it, never by an account or bank code in a request.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false"})
@AutoConfigureMockMvc
class ProxyPaymentApiTest {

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
    static final String LIM = "lim_01JD00000000000000000000X1";
    static final String E2E = "E2E01JD00000000000000000000X1";
    static final String MOBILE = "+6591234567";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired ObjectMapper json;
    @MockitoBean PaymentHub hub;
    @MockitoBean CoreHolds holds;

    @BeforeEach
    void clean() {
        jdbc.sql("TRUNCATE pay_order, pay_idempotency, pay_outbox, pay_hub_inbox, pay_proxy_lookup, pay_proxy_lookup_budget").update();
    }

    static RequestPostProcessor service(String... extra) {
        var auths = new java.util.ArrayList<org.springframework.security.core.GrantedAuthority>();
        auths.add(new SimpleGrantedAuthority("SCOPE_svc:payments.write"));
        auths.add(new SimpleGrantedAuthority("SCOPE_svc:payments.read"));
        for (String e : extra) {
            auths.add(new SimpleGrantedAuthority(e));
        }
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(auths);
    }

    /** Tan Wei Ming's mobile is registered at DBS; the hub keeps its lookup for ten minutes. */
    private void hubKnowsTanWeiMing() {
        when(hub.lookupProxy("bank-a", "MOBILE", MOBILE)).thenReturn(new ProxyFound("HUB-PXL-1", "TAN W** M***", "DBSSSGSG",
                Instant.now().plus(10, ChronoUnit.MINUTES)));
    }

    private ResultActions resolve(String key, String partyId, String method, String value) throws Exception {
        return mvc.perform(post("/api/v1/proxy-lookups").with(service()).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"partyId\":\"%s\",\"method\":\"%s\",\"value\":\"%s\"}".formatted(partyId, method, value)));
    }

    private String lookupId(ResultActions r) throws Exception {
        return json.readTree(r.andReturn().getResponse().getContentAsString()).get("lookupId").asText();
    }

    /** SGD 50.00 from Tan Wei Ming (C-1001) to a PayNow mobile, SG_P2P (profile nameCheck: REQUIRED). */
    private static String p2p(String partyId, String lookupId, String extraCreditorFields) {
        return """
                {"paymentId":"%s","paymentType":"SG_P2P","partyId":"%s",
                 "debtorAccount":{"accountId":"acc_01JD00000000000000000000A1","name":"Tan Wei Ming"},
                 "amount":{"currency":"SGD","amountMinor":5000},
                 "creditor":{"kind":"PROXY","method":"PAYNOW_MOBILE","value":"%s","proxyLookupId":"%s"%s},
                 "remittance":{"unstructured":"Dinner"},
                 "uetr":"7c9e6679-7425-40de-944b-e07fc1f90ae7","endToEndId":"%s"}"""
                .formatted(P1, partyId, MOBILE, lookupId, extraCreditorFields, E2E);
    }

    private ResultActions createOrder(String body) throws Exception {
        return mvc.perform(post("/api/v2/payment-orders").with(service()).header("Idempotency-Key", "c1")
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions call(String op, String key, String body) throws Exception {
        var req = post("/api/v2/payment-orders/" + P1 + op).with(service()).header("Idempotency-Key", key);
        if (body != null) {
            req = req.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(req);
    }

    private void validatedAndAuthorised() throws Exception {
        call(":validate", "v1", "{\"creditorDisplayName\":\"TAN W** M***\"}").andExpect(status().isOk());
        call(":authorise", "a1", "{\"limitReservationId\":\"" + LIM + "\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AUTHORISED"));
    }

    @Test
    void resolveModeShowsTheMaskedNameOnlyAndAReplayDoesNotAskTheHubAgain() throws Exception {
        hubKnowsTanWeiMing();
        ResultActions first = resolve("r1", "C-1001", "PAYNOW_MOBILE", MOBILE)
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.lookupId").value(org.hamcrest.Matchers.startsWith("pxl_")))
                .andExpect(jsonPath("$.method").value("PAYNOW_MOBILE"))
                .andExpect(jsonPath("$.proxyValue").value("*******4567"))
                .andExpect(jsonPath("$.payeeNameMasked").value("TAN W** M***"))
                .andExpect(jsonPath("$.onUs").value(false))
                .andExpect(jsonPath("$.bankCode").doesNotExist())
                .andExpect(jsonPath("$.accountNumber").doesNotExist());
        String body = first.andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain(MOBILE, "DBSSSGSG", "HUB-PXL-1");
        String id = lookupId(first);

        resolve("r1", "C-1001", "PAYNOW_MOBILE", MOBILE).andExpect(status().isOk())
                .andExpect(header().string("Idempotency-Replayed", "true")).andExpect(jsonPath("$.lookupId").value(id));
        verify(hub, times(1)).lookupProxy(anyString(), anyString(), anyString());

        String read = mvc.perform(get("/api/v1/proxy-lookups/" + id).with(service())).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andReturn().getResponse().getContentAsString();
        assertThat(read).doesNotContain(MOBILE, "DBSSSGSG", "HUB-PXL-1");
    }

    @Test
    void anUnknownMethodOrAMixedBodyNeverReachesTheHub() throws Exception {
        resolve("r1", "C-1001", "SG_FAST_ACCOUNT", MOBILE).andExpect(status().isUnprocessableEntity())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("PAYMENT_METHOD_UNKNOWN"));
        String mixed = mvc.perform(post("/api/v1/proxy-lookups").with(service()).header("Idempotency-Key", "r2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"partyId\":\"C-1001\",\"method\":\"PAYNOW_MOBILE\",\"value\":\"%s\",\"bankCode\":\"DBSSSGSG\"}"
                                .formatted(MOBILE)))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andReturn().getResponse().getContentAsString();
        assertThat(mixed).doesNotContain(MOBILE);
        verify(hub, never()).lookupProxy(anyString(), anyString(), anyString());
    }

    @Test
    void theOrderRoutesByTheStoredDestinationNotByTheRequest() throws Exception {
        hubKnowsTanWeiMing();
        String id = lookupId(resolve("r1", "C-1001", "PAYNOW_MOBILE", MOBILE).andExpect(status().isCreated()));

        // An account and a bank code smuggled into the creditor are dropped; the response masks the proxy
        String created = createOrder(p2p("C-1001", id, ",\"accountNumber\":\"9999999999\",\"bankCode\":\"EVILSGSG\""))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.creditor.proxyLookupId").value(id))
                .andExpect(jsonPath("$.creditor.value").value("*******4567"))
                .andExpect(jsonPath("$.creditor.accountNumber").doesNotExist())
                .andExpect(jsonPath("$.creditor.bankCode").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        assertThat(created).doesNotContain(MOBILE, "EVILSGSG", "9999999999");

        mvc.perform(post("/api/v1/proxy-lookups/" + id + ":confirm").with(service()).header("Idempotency-Key", "k1"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC));
        validatedAndAuthorised();
        when(hub.submit(eq("bank-a"), any())).thenReturn(new Acknowledged(
                new HubUpdate(HubStatus.ACCP, "HUB-90", null, null, Instant.now(), 1L, null)));

        call(":submit-to-hub", "s1", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ROUTED"));

        ArgumentCaptor<Instruction> sent = ArgumentCaptor.forClass(Instruction.class);
        verify(hub).submit(eq("bank-a"), sent.capture());
        assertThat(sent.getValue().creditorKind()).isEqualTo("PROXY");
        assertThat(sent.getValue().proxyLookupId()).isEqualTo("HUB-PXL-1");
        assertThat(sent.getValue().creditorAccountNumber()).isNull();
        assertThat(sent.getValue().creditorBankCode()).isNull();
        assertThat(sent.getValue().creditorName()).isEqualTo("TAN W** M***");
    }

    @Test
    void anUnconfirmedLookupStopsTheSubmissionAndNothingIsSent() throws Exception {
        hubKnowsTanWeiMing();
        String id = lookupId(resolve("r1", "C-1001", "PAYNOW_MOBILE", MOBILE).andExpect(status().isCreated()));
        createOrder(p2p("C-1001", id, "")).andExpect(status().isCreated());
        validatedAndAuthorised();

        call(":submit-to-hub", "s1", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_STATE_CONFLICT"));
        verify(hub, never()).submit(anyString(), any());
        mvc.perform(get("/api/v2/payment-orders/" + P1).with(service())).andExpect(jsonPath("$.status").value("AUTHORISED"));
    }

    @Test
    void anotherPartysLookupOrARecordModeLookupIsRefused() throws Exception {
        hubKnowsTanWeiMing();
        String tans = lookupId(resolve("r1", "C-1001", "PAYNOW_MOBILE", MOBILE).andExpect(status().isCreated()));

        // Lim Mei Ling (C-2002) quotes Tan Wei Ming's lookup
        createOrder(p2p("C-2002", tans, "")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("PROXY_LOOKUP_MISMATCH"));

        // A lookup the caller recorded itself is not a name check
        String recorded = lookupId(mvc.perform(post("/api/v1/proxy-lookups")
                        .with(service("SCOPE_svc:payments.proxy-record")).header("Idempotency-Key", "rec1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"partyId":"C-1001","proxyType":"MOBILE","proxyValue":"%s","bankCode":"DBSSSGSG",
                                 "accountNumber":"7171998877","payeeNameMasked":"TAN W** M***"}""".formatted(MOBILE)))
                .andExpect(status().isCreated()));
        mvc.perform(post("/api/v2/payment-orders").with(service()).header("Idempotency-Key", "c2")
                        .contentType(MediaType.APPLICATION_JSON).content(p2p("C-1001", recorded, "")))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("NAME_CHECK_REQUIRED"));

        // No lookup at all on a type that requires the name check
        mvc.perform(post("/api/v2/payment-orders").with(service()).header("Idempotency-Key", "c3")
                        .contentType(MediaType.APPLICATION_JSON).content(p2p("C-1001", "", "").replace(",\"proxyLookupId\":\"\"", "")))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("NAME_CHECK_REQUIRED"));
    }

    /**
     * An SG_P2P order (profile nameCheck: REQUIRED) to a creditor that is not a PROXY skips the lookup, so it would skip the
     * name check: Tan Wei Ming's SGD 50.00 to an account at DBS, to SP Services as a biller, or overseas to India answers
     * 422 NAME_CHECK_REQUIRED and stores nothing.
     */
    @Test
    void anSgP2pOrderToAnyOtherCreditorKindIsRefusedWithoutTheNameCheck() throws Exception {
        String account = "{\"kind\":\"ACCOUNT\",\"accountNumber\":\"7171998877\",\"bankCode\":\"DBSSSGSG\",\"name\":\"Tan Wei Ming\"}";
        String biller = "{\"kind\":\"BILLER\",\"billerCode\":\"SPSERVICES\",\"billReference\":\"8812345678\"}";
        String overseas = "{\"kind\":\"OVERSEAS\",\"route\":\"SWIFT\",\"country\":\"IN\",\"beneficiary\":{\"name\":\"Priya Nair\"},"
                + "\"fxQuoteRef\":\"fxq-1\"}";
        int n = 0;
        for (String creditor : java.util.List.of(account, biller, overseas)) {
            String body = p2p("C-1001", "x", "")
                    .replaceFirst("\"creditor\":\\{[^}]*}", "\"creditor\":" + java.util.regex.Matcher.quoteReplacement(creditor));
            assertThat(body).contains(creditor);
            mvc.perform(post("/api/v2/payment-orders").with(service()).header("Idempotency-Key", "k" + n++)
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                    .andExpect(jsonPath("$.code").value("NAME_CHECK_REQUIRED"));
        }
        assertThat(jdbc.sql("SELECT count(*) FROM pay_order").query(Long.class).single()).isZero();
        verify(hub, never()).submit(anyString(), any());
    }

    /** One name check backs one order: a second order of Tan Wei Ming that quotes the same lookup is refused. */
    @Test
    void oneLookupBacksOneOrder() throws Exception {
        hubKnowsTanWeiMing();
        String id = lookupId(resolve("r1", "C-1001", "PAYNOW_MOBILE", MOBILE).andExpect(status().isCreated()));
        createOrder(p2p("C-1001", id, "")).andExpect(status().isCreated());

        String second = p2p("C-1001", id, "").replace(P1, "pmt_01JD00000000000000000000X2").replace(E2E, "E2E01JD00000000000000000000X2");
        mvc.perform(post("/api/v2/payment-orders").with(service()).header("Idempotency-Key", "c2")
                        .contentType(MediaType.APPLICATION_JSON).content(second))
                .andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("PROXY_LOOKUP_MISMATCH"));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_order").query(Long.class).single()).isEqualTo(1L);
    }
}
