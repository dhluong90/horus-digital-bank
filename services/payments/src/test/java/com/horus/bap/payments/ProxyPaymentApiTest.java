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
    @Autowired com.horus.bap.payments.application.port.out.OrderV2Store store;
    @MockitoBean PaymentHub hub;
    @MockitoBean CoreHolds holds;
    @MockitoBean com.horus.bap.payments.application.port.out.CustomerStepUp stepUp;

    @BeforeEach
    void clean() {
        jdbc.sql("TRUNCATE pay_order, pay_idempotency, pay_outbox, pay_hub_inbox, pay_proxy_lookup, pay_proxy_lookup_budget, pay_step_up_use").update();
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
        // the PayNow payee is not a saved one: he confirms, then the order is authorised (D-122)
        call(":request-authorisation", "ra1", "{}").andExpect(status().isOk());
        org.mockito.Mockito.when(stepUp.consume(anyString(), anyString(), anyString(), anyString(), anyString(), org.mockito.ArgumentMatchers.anyMap()))
                .thenReturn(new com.horus.bap.payments.application.port.out.CustomerStepUp.Consumed("sup_" + P1, "PASSKEY", Instant.now()));
        call(":sign", "sg1", "{\"stepUpToken\":\"sut_newpayeenewpayeenewpayeenewpayeenew00000\"}").andExpect(status().isOk());
        call(":authorise", "a1", "{\"limitReservationId\":\"" + LIM + "\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AUTHORISED"));
    }

    /** The hub returns the registered name with the masked one: the customer sees the masked name, the bank's service reads the full one. */
    @Test
    void theRegisteredNameIsKeptServerSideAndNeverShownToTheCustomer() throws Exception {
        when(hub.lookupProxy("bank-a", "MOBILE", MOBILE)).thenReturn(new ProxyFound("HUB-PXL-1", "TAN W** M***", "DBSSSGSG",
                Instant.now().plus(10, ChronoUnit.MINUTES), "Tan Wei Ming"));
        ResultActions created = resolve("rn1", "C-1001", "PAYNOW_MOBILE", MOBILE).andExpect(status().isCreated())
                .andExpect(jsonPath("$.payeeNameMasked").value("TAN W** M***"));
        assertThat(created.andReturn().getResponse().getContentAsString()).doesNotContain("Tan Wei Ming");
        String id = lookupId(created);
        // The plain read of the lookup shows no registered name either
        String read = mvc.perform(get("/api/v1/proxy-lookups/" + id).with(service())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(read).doesNotContain("Tan Wei Ming");
        // The service scope reads the full name for screening
        mvc.perform(get("/api/v1/proxy-lookups/" + id + "/registered-name").with(service())).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.registeredName").value("Tan Wei Ming"));
        // A customer token is refused
        mvc.perform(get("/api/v1/proxy-lookups/" + id + "/registered-name")
                .with(jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.customer.read"))))
                .andExpect(status().isForbidden());
        // Another tenant cannot read it
        mvc.perform(get("/api/v1/proxy-lookups/" + id + "/registered-name")
                .with(jwt().jwt(j -> j.claim("tenant_id", "bank-b")).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.write"))))
                .andExpect(status().isNotFound());
    }

    /** The name read is never cached, carries the binding facts screening checks, and a read scope is enough (#548, #549). */
    @Test
    void theRegisteredNameReadIsNotCacheableCarriesTheBindingFactsAndAcceptsTheReadScope() throws Exception {
        when(hub.lookupProxy("bank-a", "MOBILE", MOBILE)).thenReturn(new ProxyFound("HUB-PXL-1", "TAN W** M***", "DBSSSGSG",
                Instant.now().plus(10, ChronoUnit.MINUTES), "Tan Wei Ming"));
        String id = lookupId(resolve("rn3", "C-1001", "PAYNOW_MOBILE", MOBILE).andExpect(status().isCreated()));

        mvc.perform(get("/api/v1/proxy-lookups/" + id + "/registered-name")
                .with(jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.read"))))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.registeredName").value("Tan Wei Ming"))
                .andExpect(jsonPath("$.tenantId").value("bank-a"))
                .andExpect(jsonPath("$.partyId").value("C-1001"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.expiresAt").exists());
    }

    /** #717: payment-process reads the proxy kind and value in full for the fraud assessment; a customer token and another tenant cannot. */
    @Test
    void theServiceReadsThePayeeOfALookupInFullAndNoCustomerCan() throws Exception {
        when(hub.lookupProxy("bank-a", "MOBILE", MOBILE)).thenReturn(new ProxyFound("HUB-PXL-1", "TAN W** M***", "DBSSSGSG",
                Instant.now().plus(10, ChronoUnit.MINUTES), "Tan Wei Ming"));
        String id = lookupId(resolve("py1", "C-1001", "PAYNOW_MOBILE", MOBILE).andExpect(status().isCreated()));
        mvc.perform(get("/api/v1/proxy-lookups/" + id + "/payee").with(service())).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.scheme").value("MOBILE")).andExpect(jsonPath("$.value").value(MOBILE))
                .andExpect(jsonPath("$.partyId").value("C-1001")).andExpect(jsonPath("$.tenantId").value("bank-a"));
        mvc.perform(get("/api/v1/proxy-lookups/" + id + "/payee")
                .with(jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.customer.read"))))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/proxy-lookups/" + id + "/payee")
                .with(jwt().jwt(j -> j.claim("tenant_id", "bank-b")).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.read"))))
                .andExpect(status().isNotFound());
        // The read is on the audit trail as a payee read, not a name read, and the unknown lookup is there too with found false; never the value.
        var reader = jwt().jwt(j -> j.claim("tenant_id", "bank-a").subject("payment-process")).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.read"));
        mvc.perform(get("/api/v1/proxy-lookups/pxl_unknown/payee").with(reader)).andExpect(status().isNotFound());
        var rows = jdbc.sql("SELECT kind, found, caller FROM pay_registered_name_read_audit WHERE tenant_id = 'bank-a' AND lookup_id IN (:l, 'pxl_unknown') AND kind = 'PAYEE' ORDER BY found")
                .param("l", id).query().listOfRows();
        assertThat(rows).extracting(r -> r.get("found")).containsExactly(false, true);
        // The refused read as another tenant is on its own trail: one row, not found.
        assertThat(jdbc.sql("SELECT found FROM pay_registered_name_read_audit WHERE tenant_id = 'bank-b' AND lookup_id = :l AND kind = 'PAYEE'")
                .param("l", id).query(Boolean.class).list()).containsExactly(false);
        assertThat(jdbc.sql("SELECT count(*) FROM pay_registered_name_read_audit WHERE lookup_id = :l AND kind = 'REGISTERED_NAME'").param("l", id)
                .query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM pay_registered_name_read_audit x WHERE x::text LIKE :v").param("v", "%" + MOBILE + "%")
                .query(Long.class).single()).isZero();
    }

    /** #548: every read of the registered name is audited with the caller, tenant, lookup and time, and never the name; an unknown lookup too. */
    @Test
    void everyRegisteredNameReadIsAuditedWithoutTheName() throws Exception {
        when(hub.lookupProxy("bank-a", "MOBILE", MOBILE)).thenReturn(new ProxyFound("HUB-PXL-1", "TAN W** M***", "DBSSSGSG",
                Instant.now().plus(10, ChronoUnit.MINUTES), "Tan Wei Ming"));
        String id = lookupId(resolve("rn4", "C-1001", "PAYNOW_MOBILE", MOBILE).andExpect(status().isCreated()));
        var reader = jwt().jwt(j -> j.claim("tenant_id", "bank-a").subject("payment-process")).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.read"));

        mvc.perform(get("/api/v1/proxy-lookups/" + id + "/registered-name").with(reader)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/proxy-lookups/pxl_unknown/registered-name").with(reader)).andExpect(status().isNotFound());

        var rows = jdbc.sql("SELECT tenant_id, caller, found, at FROM pay_registered_name_read_audit WHERE lookup_id = :l")
                .param("l", id).query().listOfRows();
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0)).containsEntry("tenant_id", "bank-a").containsEntry("caller", "payment-process").containsEntry("found", true);
        assertThat(rows.get(0).get("at")).isNotNull();
        assertThat(rows.get(0).toString()).doesNotContain("Tan Wei Ming");
        assertThat(jdbc.sql("SELECT count(*) FROM pay_registered_name_read_audit WHERE lookup_id = 'pxl_unknown' AND NOT found")
                .query(Integer.class).single()).isEqualTo(1);
        // the audit table has no column that could hold the name
        assertThat(jdbc.sql("SELECT string_agg(column_name, ',') FROM information_schema.columns WHERE table_name = 'pay_registered_name_read_audit'")
                .query(String.class).single()).doesNotContain("name_registered").doesNotContain("registered_name");
    }

    /** A hub that returns no name leaves none: the read says null and the caller fails closed. */
    @Test
    void aHubThatGivesNoRegisteredNameLeavesNone() throws Exception {
        hubKnowsTanWeiMing();
        String id = lookupId(resolve("rn2", "C-1001", "PAYNOW_MOBILE", MOBILE).andExpect(status().isCreated()));
        mvc.perform(get("/api/v1/proxy-lookups/" + id + "/registered-name").with(service())).andExpect(status().isOk())
                .andExpect(jsonPath("$.registeredName").doesNotExist());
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

    /**
     * #384: Tan Wei Ming's mobile moves to another person between the name check and :submit-to-hub. The hub now answers a
     * different masked name; the order answers 409 PROXY_LOOKUP_MISMATCH with a fixed detail, nothing is sent, and the order
     * stays AUTHORISED. An unchanged name submits (see theOrderRoutesByTheStoredDestinationNotByTheRequest).
     */
    @Test
    void aProxyThatChangedOwnerAfterTheNameCheckIsNotPaidAtSubmit() throws Exception {
        hubKnowsTanWeiMing();
        String id = lookupId(resolve("r1", "C-1001", "PAYNOW_MOBILE", MOBILE).andExpect(status().isCreated()));
        createOrder(p2p("C-1001", id, "")).andExpect(status().isCreated());
        mvc.perform(post("/api/v1/proxy-lookups/" + id + ":confirm").with(service()).header("Idempotency-Key", "k1"))
                .andExpect(status().isOk());
        validatedAndAuthorised();
        when(hub.lookupProxy("bank-a", "MOBILE", MOBILE)).thenReturn(new ProxyFound("HUB-PXL-2", "LIM M** L***", "OCBCSGSG",
                Instant.now().plus(10, ChronoUnit.MINUTES)));

        String body = call(":submit-to-hub", "s1", null).andExpect(status().isConflict()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("PROXY_LOOKUP_MISMATCH")).andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("TAN W", "LIM M", MOBILE);
        verify(hub, never()).submit(anyString(), any());
        mvc.perform(get("/api/v2/payment-orders/" + P1).with(service())).andExpect(jsonPath("$.status").value("AUTHORISED"));

        // The proxy is deregistered altogether: the same refusal
        when(hub.lookupProxy("bank-a", "MOBILE", MOBILE)).thenReturn(new PaymentHub.ProxyMissing());
        call(":submit-to-hub", "s2", null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PROXY_LOOKUP_MISMATCH"));
        verify(hub, never()).submit(anyString(), any());
    }

    /** #384: a hub that cannot be reached for the re-check answers 503 and nothing is sent; the order stays AUTHORISED. */
    @Test
    void aHubThatCannotRecheckThePayeeSendsNothing() throws Exception {
        hubKnowsTanWeiMing();
        String id = lookupId(resolve("r1", "C-1001", "PAYNOW_MOBILE", MOBILE).andExpect(status().isCreated()));
        createOrder(p2p("C-1001", id, "")).andExpect(status().isCreated());
        mvc.perform(post("/api/v1/proxy-lookups/" + id + ":confirm").with(service()).header("Idempotency-Key", "k1"))
                .andExpect(status().isOk());
        validatedAndAuthorised();
        when(hub.lookupProxy("bank-a", "MOBILE", MOBILE)).thenThrow(new PaymentHub.HubDown("down", null));

        call(":submit-to-hub", "s1", null).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("HUB_UNAVAILABLE"));
        verify(hub, never()).submit(anyString(), any());
    }

    /** #384, An's review of #502: one order may re-check its payee three times; the fourth submit is refused without asking the hub. */
    @Test
    void anAuthorisedOrderCannotBurnHubLookupsByRepeatingTheSubmit() throws Exception {
        hubKnowsTanWeiMing();
        String id = lookupId(resolve("r1", "C-1001", "PAYNOW_MOBILE", MOBILE).andExpect(status().isCreated()));
        createOrder(p2p("C-1001", id, "")).andExpect(status().isCreated());
        mvc.perform(post("/api/v1/proxy-lookups/" + id + ":confirm").with(service()).header("Idempotency-Key", "k1"))
                .andExpect(status().isOk());
        validatedAndAuthorised();
        when(hub.lookupProxy("bank-a", "MOBILE", MOBILE)).thenThrow(new PaymentHub.HubDown("down", null));

        for (int i = 1; i <= 3; i++) {
            call(":submit-to-hub", "s" + i, null).andExpect(status().isServiceUnavailable());
        }
        call(":submit-to-hub", "s4", null).andExpect(status().isConflict()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("PROXY_LOOKUP_MISMATCH"));
        call(":submit-to-hub", "s5", null).andExpect(status().isConflict());

        // one lookup when the customer resolved the name, three re-checks, nothing more
        verify(hub, times(4)).lookupProxy("bank-a", "MOBILE", MOBILE);
        verify(hub, never()).submit(anyString(), any());
    }

    /**
     * #388: eight orders of Tan Wei Ming race for one lookup. Exactly one is made; the rest answer 422 PROXY_LOOKUP_MISMATCH,
     * never a server error, whether the usage check or the unique index stops them.
     */
    @Test
    void racingOrdersForOneLookupAnswerOneCreatedAndTheRestUnprocessable() throws Exception {
        hubKnowsTanWeiMing();
        String id = lookupId(resolve("r1", "C-1001", "PAYNOW_MOBILE", MOBILE).andExpect(status().isCreated()));
        int n = 8;
        var pool = java.util.concurrent.Executors.newFixedThreadPool(n);
        var start = new java.util.concurrent.CountDownLatch(1);
        var results = new java.util.ArrayList<java.util.concurrent.Future<Integer>>();
        for (int i = 0; i < n; i++) {
            String body = p2p("C-1001", id, "").replace(P1, "pmt_01JD0000000000000000000R0" + i)
                    .replace(E2E, "E2E01JD0000000000000000000R0" + i);
            String key = "race" + i;
            results.add(pool.submit(() -> {
                start.await();
                return mvc.perform(post("/api/v2/payment-orders").with(service()).header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse().getStatus();
            }));
        }
        start.countDown();
        var statuses = new java.util.ArrayList<Integer>();
        for (var f : results) {
            statuses.add(f.get(30, java.util.concurrent.TimeUnit.SECONDS));
        }
        pool.shutdown();
        assertThat(statuses).containsOnly(201, 422);
        assertThat(statuses.stream().filter(x -> x == 201).count()).isEqualTo(1L);
        assertThat(jdbc.sql("SELECT count(*) FROM pay_order").query(Long.class).single()).isEqualTo(1L);
    }

    /** #388: the unique index alone, with the usage check out of the way, surfaces as the same 422 mismatch, not a 500. */
    @Test
    void theUniqueIndexViolationIsAMismatchNotAServerError() {
        var creditor = new java.util.LinkedHashMap<String, Object>();
        creditor.put("kind", "PROXY");
        creditor.put("proxyLookupId", "pxl_01JD00000000000000000000L1");
        Instant now = Instant.now();
        java.util.function.Function<String, com.horus.bap.payments.domain.model.v2.PaymentOrderV2> order = pid ->
                com.horus.bap.payments.domain.model.v2.PaymentOrderV2.create("bank-a", pid, "SG_P2P", "C-1001", null,
                        "acc_01JD00000000000000000000A1", com.horus.bap.commons.money.Money.ofMinor("SGD", 5000), creditor, null, null,
                        "7c9e6679-7425-40de-944b-e07fc1f90ae7", "E2E-" + pid, null, java.time.LocalDate.now(), now);
        store.insert(order.apply("pmt_dup_1"), "Tan Wei Ming");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> store.insert(order.apply("pmt_dup_2"), "Tan Wei Ming"))
                .isInstanceOf(com.horus.bap.payments.application.service.ProxyLookupMismatch.class);
    }
}
