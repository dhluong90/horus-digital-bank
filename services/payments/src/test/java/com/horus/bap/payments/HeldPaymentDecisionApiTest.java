package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Two people decide a payment held for a check (#676, D-148, D-149). Aisha (maker) proposes, Daniel (checker) approves, Mei (viewer) does
 * neither. Satish (C-1001) pays SGD 250.00.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false"})
@AutoConfigureMockMvc
class HeldPaymentDecisionApiTest {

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
    static final String URL = "/api/v1/held-payment-decisions";
    static final String SCOPE = "SCOPE_svc:payments.held-decisions";
    static final String MAKER = "payments-ops-maker";
    static final String CHECKER = "payments-ops-checker";
    static final RequestPostProcessor SERVICE = jwt().jwt(j -> j.claim("tenant_id", "bank-a"))
            .authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.write"), new SimpleGrantedAuthority("SCOPE_svc:payments.read"));

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;

    @BeforeEach
    void clean() {
        jdbc.sql("ALTER TABLE pay_held_payment_audit DISABLE TRIGGER ALL").update();
        jdbc.sql("TRUNCATE pay_order, pay_idempotency, pay_outbox, pay_held_payment, pay_held_payment_decision, pay_held_payment_audit").update();
        jdbc.sql("ALTER TABLE pay_held_payment_audit ENABLE TRIGGER ALL").update();
    }

    // ---- people ------------------------------------------------------------------------------------------------------

    static RequestPostProcessor person(String tenant, String who, List<String> roles, List<String> linked, String... scopes) {
        List<String> all = new ArrayList<>(roles);
        all.add("payments-operator");
        return jwt().jwt(j -> {
            j.claim("tenant_id", tenant).subject(who).claim("azp", "payments-operator").claim("preferred_username", who)
                    .claim("realm_access", Map.of("roles", all));
            if (linked != null) {
                j.claim("linked_customer_id", linked);
            }
        }).authorities(java.util.Arrays.stream(scopes).map(SimpleGrantedAuthority::new).toArray(SimpleGrantedAuthority[]::new));
    }

    static RequestPostProcessor operator(String who, String... roles) {
        return person("bank-a", who, List.of(roles), List.of("NONE"), SCOPE);
    }

    static RequestPostProcessor aisha() {
        return operator("aisha", MAKER);
    }

    static RequestPostProcessor daniel() {
        return operator("daniel", CHECKER);
    }

    /** A payment id that ends in these two characters. */
    private static String pmt(String end) {
        return "pmt_01JD00000000000000000000" + end;
    }

    // ---- steps -------------------------------------------------------------------------------------------------------

    private ResultActions send(String url, RequestPostProcessor who, String key, String body) throws Exception {
        return mvc.perform(post(url).with(who).header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private void order(String id) throws Exception {
        send("/api/v2/payment-orders", SERVICE, "c-" + id, KillSwitchApiTest.order(id, "C-1001")).andExpect(status().isCreated());
        send("/api/v2/payment-orders/" + id + ":validate", SERVICE, "v-" + id, "{}").andExpect(status().isOk());
    }

    /** Held by a process that waits for the decision, as the current process definition does. */
    private void held(String id) throws Exception {
        order(id);
        hold(id, "h-" + id, ",\"waitsForDecision\":true").andExpect(status().isOk());
        assertThat(state(id)).isEqualTo("PENDING_REVIEW");
    }

    private ResultActions hold(String id, String key, String more) throws Exception {
        return send("/api/v2/payment-orders/" + id + ":hold-for-review", SERVICE, key, "{\"reviewCaseId\":\"rc-1\"" + more + "}");
    }

    private ResultActions block(String id, String key, String more) throws Exception {
        return send("/api/v2/payment-orders/" + id + ":block", SERVICE, key, "{\"reasonCode\":\"BLOCKED_BY_BANK\"" + more + "}");
    }

    private ResultActions propose(RequestPostProcessor who, String key, String paymentId, String outcome) throws Exception {
        return send(URL, who, key, "{\"paymentId\":\"" + paymentId + "\",\"outcome\":\"" + outcome + "\",\"reason\":\"Papers seen\"}");
    }

    private String proposed(String paymentId, String outcome) throws Exception {
        return JsonPath.read(propose(aisha(), "p-" + paymentId, paymentId, outcome).andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString(), "$.decisionId");
    }

    private ResultActions approve(RequestPostProcessor who, String key, String id) throws Exception {
        return mvc.perform(post(URL + "/" + id + ":approve").with(who).header("Idempotency-Key", key).header("If-Match", "\"1\""));
    }

    private ResultActions reject(RequestPostProcessor who, String key, String id) throws Exception {
        return mvc.perform(post(URL + "/" + id + ":reject").with(who).header("Idempotency-Key", key).header("If-Match", "\"1\"")
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Wrong papers\"}"));
    }

    private ResultActions expire(String id, String key) throws Exception {
        return send("/api/v2/payment-orders/" + id + ":block", SERVICE, key, "{\"reasonCode\":\"NOT_DECIDED_IN_TIME\",\"onlyIfHeld\":true}");
    }

    private String state(String id) {
        return jdbc.sql("SELECT status FROM pay_order WHERE payment_id = ?").param(id).query(String.class).single();
    }

    private String decision(String id) {
        return jdbc.sql("SELECT status FROM pay_held_payment_decision WHERE decision_id = ?").param(id).query(String.class).single();
    }

    private List<String> audit(String paymentId) {
        return jdbc.sql("SELECT action || ' ' || proposed_by || ' ' || coalesce(decided_by, '-') || ' ' || coalesce(detail, '-') "
                + "FROM pay_held_payment_audit WHERE payment_id = ? AND action <> 'REFUSED' ORDER BY at, audit_id").param(paymentId)
                .query(String.class).list();
    }

    /** The refused attempts on a payment: step, person and the code they got. */
    private List<String> refused(String paymentId) {
        return jdbc.sql("SELECT step || ' ' || actor || ' ' || detail FROM pay_held_payment_audit WHERE payment_id = ? AND action = 'REFUSED' "
                + "ORDER BY at, audit_id").param(paymentId).query(String.class).list();
    }

    private List<String> events() {
        return jdbc.sql("SELECT event_type FROM pay_outbox WHERE event_type LIKE 'payments.held-payment-decision.%' ORDER BY 1")
                .query(String.class).list();
    }

    /** Moves the stored end of the hold to this many milliseconds from now; below 0 is in the past. */
    private void holdEndsIn(String id, long millis) {
        jdbc.sql("UPDATE pay_held_payment SET held_at = now() - interval '24 hours', waited_from = now() - interval '24 hours', "
                + "ends_at = clock_timestamp() + ? * interval '1 millisecond' WHERE payment_id = ?").param(millis).param(id).update();
    }

    /** The hold has reached its end and nobody has sent the step that ends it yet. */
    private void endHold(String id) {
        holdEndsIn(id, -1_000);
    }

    // ---- the decision ------------------------------------------------------------------------------------------------

    @Test
    void aMakerProposesAndACheckerLetsThePaymentGo() throws Exception {
        held(pmt("01"));
        String body = propose(aisha(), "k1", pmt("01"), "RELEASE").andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(header().string("ETag", "\"1\"")).andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
                .andExpect(jsonPath("$.proposedBy").value("aisha")).andReturn().getResponse().getContentAsString();
        assertThat(((Number) JsonPath.read(body, "$.secondsLeft")).longValue()).isBetween(86_000L, 86_400L);
        assertThat(state(pmt("01"))).as("a proposal moves nothing").isEqualTo("PENDING_REVIEW");
        String id = JsonPath.read(body, "$.decisionId");

        approve(daniel(), "k2", id).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(header().string("ETag", "\"2\""))
                .andExpect(jsonPath("$.status").value("APPROVED")).andExpect(jsonPath("$.decidedBy").value("daniel"))
                .andExpect(jsonPath("$.secondsLeft").doesNotExist());
        assertThat(state(pmt("01"))).isEqualTo("VALIDATED");
        assertThat(audit(pmt("01"))).containsExactly("PROPOSED aisha - Papers seen", "APPROVED aisha daniel Papers seen");
        assertThat(events()).containsExactly("payments.held-payment-decision.approved.v1", "payments.held-payment-decision.proposed.v1");
        assertThat(jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.order.screened.v2'").query(Integer.class).single())
                .isEqualTo(1);
        assertThat(jdbc.sql("SELECT string_agg(o::text, ' ') FROM pay_outbox o WHERE event_type LIKE 'payments.held-payment-decision.%'")
                .query(String.class).single()).doesNotContain("Papers seen").doesNotContain("C-1001").doesNotContain("partyId").doesNotContain("holdEndsAt");
    }

    @Test
    void aRefusalNeedsTwoPeopleTooAndKeepsTheReasonOffTheOrder() throws Exception {
        held(pmt("02"));
        String id = proposed(pmt("02"), "REFUSE");
        assertThat(state(pmt("02"))).isEqualTo("PENDING_REVIEW");
        approve(daniel(), "k2", id).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("REFUSE"));
        assertThat(state(pmt("02"))).isEqualTo("BLOCKED");
        mvc.perform(get("/api/v2/payment-orders/pmt_01JD0000000000000000000002").with(SERVICE)).andExpect(status().isOk())
                .andExpect(content().string(not(containsString("Papers seen"))));
    }

    @Test
    void aProposalTurnedDownLeavesThePaymentHeldAndANewOneMayFollow() throws Exception {
        held(pmt("03"));
        String id = proposed(pmt("03"), "RELEASE");
        propose(operator("ben", MAKER), "k9", pmt("03"), "REFUSE").andExpect(status().isConflict()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("HELD_PAYMENT_DECISION_WAITING"));
        reject(daniel(), "k2", id).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("REJECTED")).andExpect(jsonPath("$.decisionReason").value("Wrong papers"));
        assertThat(state(pmt("03"))).isEqualTo("PENDING_REVIEW");
        assertThat(audit(pmt("03"))).containsExactly("PROPOSED aisha - Papers seen", "REJECTED aisha daniel Wrong papers");
        propose(aisha(), "k3", pmt("03"), "REFUSE").andExpect(status().isCreated());
    }

    // ---- who ---------------------------------------------------------------------------------------------------------

    @Test
    void theRoleAndTheScopeAreBothChecked() throws Exception {
        held(pmt("04"));
        propose(operator("mei", "payments-ops-viewer"), "a1", pmt("04"), "RELEASE").andExpect(status().isForbidden());
        propose(daniel(), "a2", pmt("04"), "RELEASE").andExpect(status().isForbidden());
        propose(person("bank-a", "aisha", List.of(MAKER), List.of("NONE"), "SCOPE_payments:operator", "SCOPE_svc:payments.ops.make"), "a3",
                pmt("04"), "RELEASE").andExpect(status().isForbidden());
        propose(SERVICE, "a4", pmt("04"), "RELEASE").andExpect(status().isForbidden());
        propose(jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(new SimpleGrantedAuthority(SCOPE)), "a5", pmt("04"), "RELEASE")
                .andExpect(status().isForbidden());
        String id = proposed(pmt("04"), "RELEASE");
        for (RequestPostProcessor who : List.of(operator("mei", "payments-ops-viewer"), operator("ben", MAKER), SERVICE)) {
            approve(who, "b1", id).andExpect(status().isForbidden());
            reject(who, "b2", id).andExpect(status().isForbidden());
        }
        mvc.perform(get(URL).with(operator("mei", "payments-ops-viewer"))).andExpect(status().isForbidden());
        mvc.perform(get(URL + "/" + id).with(operator("mei", "payments-ops-viewer"))).andExpect(status().isForbidden());
        assertThat(state(pmt("04"))).isEqualTo("PENDING_REVIEW");
        assertThat(decision(id)).isEqualTo("PENDING_APPROVAL");
    }

    /** A signed-in operator with the scope and the wrong role leaves a row; a call without the scope or without a person does not. */
    @Test
    void aWrongRoleIsRecordedForEachCommand() throws Exception {
        held(pmt("RA"));
        propose(daniel(), "p1", pmt("RA"), "RELEASE").andExpect(status().isForbidden()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("FORBIDDEN")).andExpect(jsonPath("$.detail").value("The token does not allow this operation."));
        assertThat(refused(pmt("RA"))).containsExactly("PROPOSE daniel FORBIDDEN");

        propose(aisha(), "p2", pmt("RA"), "RELEASE").andExpect(status().isCreated());
        String id = jdbc.sql("SELECT decision_id FROM pay_held_payment_decision WHERE payment_id = ?").param(pmt("RA")).query(String.class).single();
        approve(operator("ben", MAKER), "p3", id).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        reject(operator("mei", "payments-ops-viewer"), "p4", id).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        approve(operator("noa"), "p5", id).andExpect(status().isForbidden());
        List<String> rows = List.of("PROPOSE daniel FORBIDDEN", "APPROVE ben FORBIDDEN", "REJECT mei FORBIDDEN", "APPROVE noa FORBIDDEN");
        assertThat(refused(pmt("RA"))).containsExactlyElementsOf(rows);

        RequestPostProcessor noScope = person("bank-a", "daniel", List.of(MAKER, CHECKER), List.of("NONE"), "SCOPE_payments:operator");
        for (RequestPostProcessor who : List.of(noScope, SERVICE)) {
            propose(who, "p6", pmt("RA"), "RELEASE").andExpect(status().isForbidden());
            approve(who, "p7", id).andExpect(status().isForbidden());
            reject(who, "p8", id).andExpect(status().isForbidden());
        }
        assertThat(refused(pmt("RA"))).containsExactlyElementsOf(rows);
        assertThat(state(pmt("RA"))).isEqualTo("PENDING_REVIEW");
        assertThat(decision(id)).isEqualTo("PENDING_APPROVAL");
    }

    /** The role comes before everything else: no hint about the request or the decision, and no stored answer for a role taken away. */
    @Test
    void aWrongRoleLearnsNothing() throws Exception {
        held(pmt("RB"));
        propose(aisha(), "q1", pmt("RB"), "RELEASE").andExpect(status().isCreated());
        propose(operator("aisha", CHECKER), "q1", pmt("RB"), "RELEASE").andExpect(status().isForbidden());
        String id = jdbc.sql("SELECT decision_id FROM pay_held_payment_decision WHERE payment_id = ?").param(pmt("RB")).query(String.class).single();
        approve(operator("ben", MAKER), "q2", "hpd_unknown").andExpect(status().isForbidden());
        mvc.perform(post(URL + "/" + id + ":approve").with(operator("ben", MAKER)).header("Idempotency-Key", "q3")).andExpect(status().isForbidden());
        send(URL, daniel(), "q4", "{}").andExpect(status().isForbidden());
        approve(daniel(), "q5", id).andExpect(status().isOk());
        approve(operator("daniel", MAKER), "q5", id).andExpect(status().isForbidden());
        assertThat(refused(pmt("RB"))).containsExactly("PROPOSE aisha FORBIDDEN", "APPROVE ben FORBIDDEN", "APPROVE daniel FORBIDDEN");
    }

    /** The payment is paid by a name check that ends this many seconds from now. */
    private void nameCheckEndsIn(String paymentId, int seconds) {
        String lookup = "pxl_" + paymentId;
        jdbc.sql("DELETE FROM pay_proxy_lookup WHERE lookup_id = ?").param(lookup).update();
        jdbc.sql("INSERT INTO pay_proxy_lookup (tenant_id, lookup_id, party_id, proxy_type, proxy_value, payee_name_masked, status, expires_at, "
                + "created_at) VALUES ('bank-a', ?, 'C-1001', 'MOBILE', '+6591234567', 'T** A* K**', 'CONFIRMED', "
                + "clock_timestamp() + ? * interval '1 second', now())").param(lookup).param(seconds).update();
        jdbc.sql("UPDATE pay_order SET creditor = jsonb_build_object('kind', 'PROXY', 'proxyLookupId', ?::text) WHERE payment_id = ?")
                .param(lookup).param(paymentId).update();
    }

    @Test
    void theAnswerSaysWhenTheNameCheckHasEnded() throws Exception {
        for (String end : List.of("NA", "NB", "NC")) {
            held(pmt(end));
        }
        nameCheckEndsIn(pmt("NA"), -1);
        nameCheckEndsIn(pmt("NB"), 600);
        String body = propose(aisha(), "n1", pmt("NA"), "RELEASE").andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.nameCheckEnded").value(true)).andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("T** A* K**").doesNotContain("91234567").doesNotContain("pxl_");
        String ended = JsonPath.read(body, "$.decisionId");
        String valid = proposed(pmt("NB"), "RELEASE");
        String notNeeded = proposed(pmt("NC"), "RELEASE");

        mvc.perform(get(URL + "/" + ended).with(daniel())).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.nameCheckEnded").value(true));
        mvc.perform(get(URL + "/" + valid).with(daniel())).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.nameCheckEnded").value(false));
        mvc.perform(get(URL + "/" + notNeeded).with(daniel())).andExpect(status().isOk()).andExpect(jsonPath("$.nameCheckEnded").doesNotExist());
        mvc.perform(get(URL).with(daniel())).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.data[0].nameCheckEnded").doesNotExist())
                .andExpect(jsonPath("$.data[1].nameCheckEnded").value(false)).andExpect(jsonPath("$.data[2].nameCheckEnded").value(true));

        nameCheckEndsIn(pmt("NB"), -1);
        mvc.perform(get(URL + "/" + valid).with(daniel())).andExpect(jsonPath("$.nameCheckEnded").value(true));
        reject(daniel(), "n2", valid).andExpect(status().isOk()).andExpect(jsonPath("$.nameCheckEnded").doesNotExist());
    }

    /** #701: a check the hub made and the customer confirmed is renewed after the release, unless there is no full name to compare. */
    @Test
    void anEndedNameCheckThatWillBeRenewedIsNotShownAsEnded() throws Exception {
        held(pmt("ND"));
        nameCheckEndsIn(pmt("ND"), -1);
        jdbc.sql("UPDATE pay_order SET payment_type = 'SG_P2P' WHERE payment_id = ?").param(pmt("ND")).update();
        jdbc.sql("UPDATE pay_proxy_lookup SET method = 'PAYNOW_MOBILE', hub_lookup_id = 'HUB-1', bank_code = 'DBSSSGSG', "
                + "payee_name_registered = 'Tan Ah Kow' WHERE lookup_id = ?").param("pxl_" + pmt("ND")).update();
        String id = proposed(pmt("ND"), "RELEASE");
        mvc.perform(get(URL + "/" + id).with(daniel())).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.nameCheckEnded").value(false));

        jdbc.sql("UPDATE pay_proxy_lookup SET payee_name_registered = NULL WHERE lookup_id = ?").param("pxl_" + pmt("ND")).update();
        mvc.perform(get(URL + "/" + id).with(daniel())).andExpect(jsonPath("$.nameCheckEnded").value(true));
        jdbc.sql("UPDATE pay_proxy_lookup SET expires_at = now() + interval '10 minutes' WHERE lookup_id = ?").param("pxl_" + pmt("ND")).update();
        mvc.perform(get(URL + "/" + id).with(daniel())).andExpect(jsonPath("$.nameCheckEnded").value(true));
    }

    @Test
    void nobodyDecidesTheirOwnProposalEvenWithBothRoles() throws Exception {
        held(pmt("05"));
        RequestPostProcessor both = operator("lee", MAKER, CHECKER);
        String id = JsonPath.read(propose(both, "k1", pmt("05"), "RELEASE").andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString(), "$.decisionId");
        approve(both, "k2", id).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("FOUR_EYES_REQUIRED"));
        reject(both, "k3", id).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("FOUR_EYES_REQUIRED"));
        assertThat(state(pmt("05"))).isEqualTo("PENDING_REVIEW");
        assertThat(refused(pmt("05"))).as("kept although both attempts rolled back")
                .containsExactly("APPROVE lee FOUR_EYES_REQUIRED", "REJECT lee FOUR_EYES_REQUIRED");
        assertThatThrownBy(() -> jdbc.sql("UPDATE pay_held_payment_decision SET status = 'APPROVED', decided_by = 'lee', decided_at = now()")
                .update()).hasMessageContaining("check constraint");
    }

    @Test
    void anOperatorWhoIsThePayingCustomerOrCannotBeToldApartIsRefused() throws Exception {
        held(pmt("06"));
        propose(person("bank-a", "aisha", List.of(MAKER), List.of("C-1001"), SCOPE), "k1", pmt("06"), "RELEASE")
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("OPERATOR_IS_PARTY"));
        propose(person("bank-a", "aisha", List.of(MAKER), null, SCOPE), "k2", pmt("06"), "RELEASE")
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FOUR_EYES_IDENTITY_UNKNOWN"));
        String id = proposed(pmt("06"), "RELEASE");
        approve(person("bank-a", "daniel", List.of(CHECKER), List.of("C-1001"), SCOPE), "k3", id)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("OPERATOR_IS_PARTY"));
        approve(person("bank-a", "daniel", List.of(CHECKER), null, SCOPE), "k4", id)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FOUR_EYES_IDENTITY_UNKNOWN"));
        assertThat(state(pmt("06"))).isEqualTo("PENDING_REVIEW");
        assertThat(refused(pmt("06"))).containsExactly("PROPOSE aisha OPERATOR_IS_PARTY", "PROPOSE aisha FOUR_EYES_IDENTITY_UNKNOWN",
                "APPROVE daniel OPERATOR_IS_PARTY", "APPROVE daniel FOUR_EYES_IDENTITY_UNKNOWN");
    }

    /** Two staff logins of one customer are one person: Siti (C-2002) proposes as one login and cannot approve as the other. */
    @Test
    void twoLoginsOfOneCustomerAreNotTwoPeople() throws Exception {
        held(pmt("17"));
        String body = propose(person("bank-a", "siti-ops", List.of(MAKER), List.of("C-2002"), SCOPE), "k1", pmt("17"), "RELEASE")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(body, "$.decisionId");
        approve(person("bank-a", "siti-check", List.of(CHECKER), List.of("C-3003", "C-2002"), SCOPE), "k2", id)
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("FOUR_EYES_REQUIRED"));
        assertThat(refused(pmt("17"))).containsExactly("APPROVE siti-check FOUR_EYES_REQUIRED");
        approve(person("bank-a", "daniel", List.of(CHECKER), List.of("C-3003"), SCOPE), "k3", id).andExpect(status().isOk());
        assertThat(state(pmt("17"))).isEqualTo("VALIDATED");
    }

    @Test
    void anotherBankSeesNothing() throws Exception {
        held(pmt("07"));
        String id = proposed(pmt("07"), "RELEASE");
        RequestPostProcessor maker = person("bank-b", "aisha", List.of(MAKER), List.of("NONE"), SCOPE);
        RequestPostProcessor checker = person("bank-b", "zoe", List.of(CHECKER), List.of("NONE"), SCOPE);
        propose(maker, "k1", pmt("07"), "REFUSE").andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("ORDER_NOT_FOUND"));
        approve(checker, "k2", id).andExpect(status().isNotFound());
        reject(checker, "k3", id).andExpect(status().isNotFound());
        mvc.perform(get(URL + "/" + id).with(checker)).andExpect(status().isNotFound());
        mvc.perform(get(URL).with(checker)).andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(0));
    }

    // ---- once, and in time -------------------------------------------------------------------------------------------

    @Test
    void aRetryGetsTheFirstAnswerAndMovesNothingTwice() throws Exception {
        held(pmt("08"));
        String first = propose(aisha(), "k1", pmt("08"), "RELEASE").andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        propose(aisha(), "k1", pmt("08"), "RELEASE").andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(content().json(first));
        propose(aisha(), "k1", pmt("08"), "REFUSE").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSE_MISMATCH"));
        String id = JsonPath.read(first, "$.decisionId");
        approve(daniel(), "k2", id).andExpect(status().isOk());
        approve(daniel(), "k2", id).andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.status").value("APPROVED"));
        approve(operator("eve", CHECKER), "k2", id).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSE_MISMATCH"));
        approve(operator("eve", CHECKER), "k3", id).andExpect(status().isPreconditionFailed());
        mvc.perform(post(URL + "/" + id + ":approve").with(operator("eve", CHECKER)).header("Idempotency-Key", "k4").header("If-Match", "\"2\""))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("HELD_PAYMENT_DECISION_STATE_CONFLICT"));
        mvc.perform(post(URL + "/" + id + ":approve").with(daniel()).header("Idempotency-Key", "k5")).andExpect(status().isPreconditionRequired());
        assertThat(audit(pmt("08"))).hasSize(2);
        assertThat(events()).hasSize(2);
    }

    @Test
    void ofTwoApprovalsAtOnceOneSucceeds() throws Exception {
        for (int i = 0; i < 8; i++) {
            String po = pmt("R" + i);
            held(po);
            String id = proposed(po, "RELEASE");
            List<Integer> answers = together(() -> approve(daniel(), "d-" + po, id).andReturn().getResponse().getStatus(),
                    () -> approve(operator("eve", CHECKER), "e-" + po, id).andReturn().getResponse().getStatus());
            assertThat(answers).containsOnlyOnce(200).containsAnyOf(409, 412);
            assertThat(state(po)).isEqualTo("VALIDATED");
            assertThat(audit(po)).hasSize(2);
        }
    }

    /** An approval and the end of the hold meet around the stored end: never both, and the payment shows the one that counted. */
    @Test
    void ofAnApprovalAndTheEndOfTheHoldNeverBothTakeEffect() throws Exception {
        for (int i = 0; i < 10; i++) {
            String po = pmt("X" + i);
            held(po);
            String id = proposed(po, "RELEASE");
            holdEndsIn(po, i * 5L);
            List<Integer> answers = together(() -> approve(daniel(), "d-" + po, id).andReturn().getResponse().getStatus(),
                    () -> expire(po, "x-" + po).andReturn().getResponse().getStatus());
            assertThat(answers.get(0)).as("412 when the proposal lapsed first").isIn(200, 409, 412);
            assertThat(answers.get(1)).isIn(200, 409);
            assertThat(answers).isNotEqualTo(List.of(200, 200));
            boolean approved = answers.get(0) == 200;
            boolean ended = answers.get(1) == 200;
            assertThat(state(po)).isEqualTo(approved ? "VALIDATED" : ended ? "BLOCKED" : "PENDING_REVIEW");
            assertThat(decision(id)).isEqualTo(approved ? "APPROVED" : ended ? "LAPSED" : "PENDING_APPROVAL");
        }
    }

    @Test
    void aWaitingProposalLapsesWhenThePaymentLeavesTheHold() throws Exception {
        held(pmt("09"));
        String id = proposed(pmt("09"), "RELEASE");
        expire(pmt("09"), "x0").andExpect(status().isConflict()); // before the end nothing lapses
        assertThat(decision(id)).isEqualTo("PENDING_APPROVAL");
        endHold(pmt("09"));
        expire(pmt("09"), "x1").andExpect(status().isOk()).andExpect(openApi().isValid(SPEC));
        mvc.perform(get(URL + "/" + id).with(daniel())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("LAPSED")).andExpect(jsonPath("$.decidedBy").doesNotExist())
                .andExpect(jsonPath("$.secondsLeft").doesNotExist());
        assertThat(audit(pmt("09"))).containsExactly("PROPOSED aisha - Papers seen", "LAPSED aisha - -");
        assertThat(events()).contains("payments.held-payment-decision.lapsed.v1");
        propose(aisha(), "k5", pmt("09"), "RELEASE").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PAYMENT_NOT_HELD"));
    }

    @Test
    void theExpiryNeverBlocksAPaymentThatWasLetGo() throws Exception {
        held(pmt("10"));
        approve(daniel(), "k2", proposed(pmt("10"), "RELEASE")).andExpect(status().isOk());
        endHold(pmt("10"));
        expire(pmt("10"), "x1").andExpect(status().isConflict()).andExpect(openApi().isValid(SPEC));
        assertThat(state(pmt("10"))).isEqualTo("VALIDATED");
    }

    @Test
    void nothingIsDecidedAfterTheEnd() throws Exception {
        held(pmt("11"));
        String id = proposed(pmt("11"), "RELEASE");
        endHold(pmt("11"));
        approve(daniel(), "k2", id).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("HELD_PAYMENT_TIME_ENDED"));
        reject(daniel(), "k3", id).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("HELD_PAYMENT_TIME_ENDED"));
        held(pmt("12"));
        endHold(pmt("12"));
        propose(aisha(), "k4", pmt("12"), "RELEASE").andExpect(status().isConflict()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("HELD_PAYMENT_TIME_ENDED"));
        assertThat(state(pmt("11"))).isEqualTo("PENDING_REVIEW");
        // The step that ends the hold comes later and still finds the payment held.
        expire(pmt("11"), "x1").andExpect(status().isOk());
        assertThat(state(pmt("11"))).isEqualTo("BLOCKED");
        assertThat(decision(id)).isEqualTo("LAPSED");
    }

    /** One end for everybody: the proposal, the order read and the table show the same time, and the seconds left count down to it. */
    @Test
    void theTimeLeftCountsToTheStoredEnd() throws Exception {
        held(pmt("20"));
        holdEndsIn(pmt("20"), 3_600_000);
        String body = propose(aisha(), "k1", pmt("20"), "RELEASE").andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        java.time.Instant stored = jdbc.sql("SELECT ends_at FROM pay_held_payment WHERE payment_id = ?").param(pmt("20"))
                .query(java.sql.Timestamp.class).single().toInstant();
        assertThat(java.time.Instant.parse(JsonPath.<String>read(body, "$.holdEndsAt"))).isEqualTo(stored);
        assertThat(((Number) JsonPath.read(body, "$.secondsLeft")).longValue()).isBetween(3_500L, 3_600L);
        String order = mvc.perform(get("/api/v2/payment-orders/" + pmt("20")).with(SERVICE)).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        assertThat(java.time.Instant.parse(JsonPath.<String>read(order, "$.holdEndsAt"))).isEqualTo(stored);
    }

    @Test
    void aPaymentHeldBeforeTheUpgradeCanOnlyBeRefusedAndCountsFromItsLastChange() throws Exception {
        held(pmt("13"));
        held(pmt("14"));
        held(pmt("18"));
        String release = proposed(pmt("18"), "RELEASE");
        jdbc.sql("DELETE FROM pay_held_payment").update();
        jdbc.sql("UPDATE pay_order SET updated_at = now() - interval '25 hours' WHERE payment_id = ?").param(pmt("14")).update();
        propose(aisha(), "k1", pmt("13"), "RELEASE").andExpect(status().isConflict()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("HELD_PAYMENT_RELEASE_NOT_ALLOWED"));
        approve(daniel(), "k2", proposed(pmt("13"), "REFUSE")).andExpect(status().isOk());
        assertThat(state(pmt("13"))).isEqualTo("BLOCKED");
        propose(aisha(), "k3", pmt("14"), "REFUSE").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("HELD_PAYMENT_TIME_ENDED"));
        approve(daniel(), "k4", release).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("HELD_PAYMENT_RELEASE_NOT_ALLOWED"));
        assertThat(state(pmt("18"))).isEqualTo("PENDING_REVIEW");
    }

    @Test
    void onlyAHeldPaymentCanBeDecidedAndTheRequestIsChecked() throws Exception {
        order(pmt("15"));
        propose(aisha(), "k1", pmt("15"), "RELEASE").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PAYMENT_NOT_HELD"));
        propose(aisha(), "k2", pmt("NX"), "RELEASE").andExpect(status().isNotFound());
        propose(aisha(), "k3", pmt("15"), "MAYBE").andExpect(status().isUnprocessableContent());
        send(URL, aisha(), "k4", "{\"paymentId\":\"pmt_01JD0000000000000000000015\",\"outcome\":\"RELEASE\",\"reason\":\" \"}").andExpect(status().isUnprocessableContent());
        send(URL, aisha(), "k5", "{\"paymentId\":\"pmt_01JD0000000000000000000015\",\"outcome\":\"RELEASE\",\"reason\":\"" + "x".repeat(501) + "\"}")
                .andExpect(status().isUnprocessableContent());
    }

    @Test
    void theListIsNewestFirstAndPaged() throws Exception {
        for (int i = 0; i < 3; i++) {
            held(pmt("L" + i));
            proposed(pmt("L" + i), "RELEASE");
        }
        String page = mvc.perform(get(URL).param("status", "PENDING_APPROVAL").param("limit", "2").with(daniel())).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.data[*].paymentId").value(org.hamcrest.Matchers.contains(pmt("L2"), pmt("L1"))))
                .andReturn().getResponse().getContentAsString();
        mvc.perform(get(URL).param("limit", "2").param("cursor", JsonPath.<String>read(page, "$.nextCursor")).with(aisha()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[*].paymentId").value(org.hamcrest.Matchers.contains(pmt("L0"))))
                .andExpect(jsonPath("$.nextCursor").doesNotExist());
        mvc.perform(get(URL).param("paymentId", pmt("L1")).with(aisha())).andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test
    void theAuditCannotBeChanged() throws Exception {
        held(pmt("16"));
        proposed(pmt("16"), "RELEASE");
        for (String sql : List.of("UPDATE pay_held_payment_audit SET detail = 'x'", "DELETE FROM pay_held_payment_audit",
                "TRUNCATE pay_held_payment_audit")) {
            assertThatThrownBy(() -> jdbc.sql(sql).update()).hasMessageContaining("append-only");
        }
        assertThat(audit(pmt("16"))).hasSize(1);
    }

    /** A viewer's trace and masked export name both people and the outcome, but never the operators' reason. */
    @Test
    void theTraceShowsBothPeopleButNotTheReason() throws Exception {
        held(pmt("TR"));
        approve(daniel(), "a-tr", proposed(pmt("TR"), "RELEASE")).andExpect(status().isOk());
        RequestPostProcessor mei = person("bank-a", "mei", List.of("payments-ops-viewer"), null, "SCOPE_svc:payments.ops.read");
        String trace = mvc.perform(get("/api/v1/ops/payments/" + pmt("TR") + "/trace").with(mei))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andReturn().getResponse().getContentAsString();
        assertThat(trace).containsSubsequence("PROPOSED RELEASE", "APPROVED RELEASE").contains("aisha", "daniel").doesNotContain("Papers seen");
        String export = send("/api/v1/ops/payments/" + pmt("TR") + ":export-evidence", mei, "x-tr", "{\"reason\":\"customer dispute 4471\"}")
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andReturn().getResponse().getContentAsString();
        assertThat(export).contains("APPROVED RELEASE").doesNotContain("Papers seen");
    }

    // ---- a release needs somebody who sends the payment on --------------------------------------------------------------

    private void assertOnlyRefusable(String id, String key) throws Exception {
        propose(aisha(), key + "-r", id, "RELEASE").andExpect(status().isConflict()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("HELD_PAYMENT_RELEASE_NOT_ALLOWED"));
        String refusal = JsonPath.read(propose(aisha(), key + "-f", id, "REFUSE").andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString(), "$.decisionId");
        approve(daniel(), key + "-a", refusal).andExpect(status().isOk());
        assertThat(state(id)).isEqualTo("BLOCKED");
    }

    @Test
    void aHoldThatNobodyWaitsForCanOnlyBeRefused() throws Exception {
        order(pmt("W0"));
        hold(pmt("W0"), "w0", "").andExpect(status().isOk());
        assertOnlyRefusable(pmt("W0"), "w0");
        order(pmt("W1"));
        hold(pmt("W1"), "w1", ",\"waitsForDecision\":false").andExpect(status().isOk());
        assertOnlyRefusable(pmt("W1"), "w1");
    }

    @Test
    void aNewHoldOfTheSamePaymentStartsWithoutTheFlag() throws Exception {
        held(pmt("W2"));
        approve(daniel(), "w2", proposed(pmt("W2"), "RELEASE")).andExpect(status().isOk());
        hold(pmt("W2"), "w2-again", "").andExpect(status().isOk());
        assertOnlyRefusable(pmt("W2"), "w2");
    }

    /** A replica of the release before writes the hold without the flag: over an earlier hold that had it, and under a waiting proposal. */
    @Test
    void aHoldWrittenByAnOlderReplicaCanOnlyBeRefused() throws Exception {
        held(pmt("W3"));
        String release = proposed(pmt("W3"), "RELEASE");
        jdbc.sql("INSERT INTO pay_held_payment (tenant_id, payment_id, held_at, ends_at) VALUES ('bank-a', ?, clock_timestamp(), "
                + "clock_timestamp() + interval '24 hours') ON CONFLICT (tenant_id, payment_id) DO UPDATE SET held_at = EXCLUDED.held_at, "
                + "ends_at = EXCLUDED.ends_at").param(pmt("W3")).update();
        approve(daniel(), "w3", release).andExpect(status().isConflict()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("HELD_PAYMENT_RELEASE_NOT_ALLOWED"));
        assertThat(state(pmt("W3"))).isEqualTo("PENDING_REVIEW");
        assertThat(decision(release)).isEqualTo("PENDING_APPROVAL");
        reject(daniel(), "w3-r", release).andExpect(status().isOk());
        assertOnlyRefusable(pmt("W3"), "w3");
    }

    // ---- one caller alone cannot refuse a held payment -----------------------------------------------------------------

    @Test
    void aHeldPaymentCannotBeBlockedBeforeItsEnd() throws Exception {
        held(pmt("Y0"));
        String id = proposed(pmt("Y0"), "REFUSE");
        int n = 0;
        // The last one names what only an approved decision may use: a request cannot choose it.
        for (String more : List.of("", ",\"onlyIfHeld\":false", ",\"onlyIfHeld\":true", ",\"step\":\"REFUSE_HELD\",\"decisionId\":\"" + id + "\"")) {
            block(pmt("Y0"), "y0-" + n++, more).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PAYMENT_STATE_CONFLICT"));
        }
        assertThat(state(pmt("Y0"))).isEqualTo("PENDING_REVIEW");
        assertThat(decision(id)).isEqualTo("PENDING_APPROVAL");
        approve(daniel(), "y0-a", id).andExpect(status().isOk());
        assertThat(state(pmt("Y0"))).isEqualTo("BLOCKED");
    }

    @Test
    void aBlockStillWorksBeforeAHoldAndAfterItsEnd() throws Exception {
        order(pmt("Y1"));
        block(pmt("Y1"), "y1", "").andExpect(status().isOk()).andExpect(openApi().isValid(SPEC));
        assertThat(state(pmt("Y1"))).isEqualTo("BLOCKED");
        held(pmt("Y2"));
        String id = proposed(pmt("Y2"), "RELEASE");
        endHold(pmt("Y2"));
        block(pmt("Y2"), "y2", "").andExpect(status().isOk());
        assertThat(state(pmt("Y2"))).isEqualTo("BLOCKED");
        assertThat(decision(id)).isEqualTo("LAPSED");
    }

    @Test
    void ofABlockAndAnApprovalAtOnceOneCounts() throws Exception {
        for (int i = 0; i < 12; i++) {
            String po = pmt("Z" + (char) ('A' + i));
            boolean release = i % 2 == 0;
            held(po);
            String id = proposed(po, release ? "RELEASE" : "REFUSE");
            if (i >= 4) {
                holdEndsIn(po, (i - 4) * 6L); // the first rounds are well before the end: only the approval may count
            }
            List<Integer> answers = together(() -> approve(daniel(), "d-" + po, id).andReturn().getResponse().getStatus(),
                    () -> block(po, "b-" + po, "").andReturn().getResponse().getStatus());
            assertThat(answers.get(0)).isIn(200, 409, 412);
            // A release that came first leaves the order VALIDATED, where a block is a new step of its own and still allowed.
            assertThat(answers.get(1)).isIn(200, 409);
            boolean approved = answers.get(0) == 200;
            boolean blocked = answers.get(1) == 200;
            if (i < 4) {
                assertThat(approved).isTrue();
            }
            assertThat(decision(id)).isEqualTo(approved ? "APPROVED" : blocked ? "LAPSED" : "PENDING_APPROVAL");
            assertThat(state(po)).isEqualTo(blocked || approved && !release ? "BLOCKED" : approved ? "VALIDATED" : "PENDING_REVIEW");
            assertThat(approved && blocked).as("a refusal counts once").isIn(false, release);
        }
    }

    // ---- refusals under load -------------------------------------------------------------------------------------------

    /** More refused attempts at once than there are database connections: every one is answered and recorded. */
    @Test
    void manyRefusedAttemptsAtOnceAreAllRecorded() throws Exception {
        held(pmt("V0"));
        String id = proposed(pmt("V0"), "RELEASE");
        int many = 24;
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Integer>> answers = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(many)) {
            for (int i = 0; i < many; i++) {
                String key = "v" + i;
                answers.add(pool.submit(() -> {
                    go.await();
                    return approve(operator("aisha", MAKER, CHECKER), key, id).andReturn().getResponse().getStatus();
                }));
            }
            go.countDown();
            for (Future<Integer> a : answers) {
                assertThat(a.get(20, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(422);
            }
        }
        assertThat(refused(pmt("V0"))).hasSize(many).containsOnly("APPROVE aisha FOUR_EYES_REQUIRED");
    }

    // ---- the old service route ---------------------------------------------------------------------------------------

    static final RequestPostProcessor PROCESS = jwt().jwt(j -> j.claim("tenant_id", "bank-a").subject("service-account-payment-process-svc"))
            .authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.write"), new SimpleGrantedAuthority("SCOPE_svc:payments.read"));

    private ResultActions clearReview(String id, String key) throws Exception {
        return send("/api/v2/payment-orders/" + id + ":clear-review", PROCESS, key, "{\"reviewCaseId\":\"rc-1\"}");
    }

    @Test
    void theOldRouteNeverReleasesAHeldPayment() throws Exception {
        held(pmt("19"));
        clearReview(pmt("19"), "c1").andExpect(status().isConflict()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("PAYMENT_STATE_CONFLICT"));
        assertThat(state(pmt("19"))).isEqualTo("PENDING_REVIEW");
        assertThat(refused(pmt("19"))).containsExactly("CLEAR_REVIEW service-account-payment-process-svc PAYMENT_STATE_CONFLICT");

        // Released once by two people, then held again: the earlier approval does not open the old route.
        approve(daniel(), "a1", proposed(pmt("19"), "RELEASE")).andExpect(status().isOk());
        send("/api/v2/payment-orders/" + pmt("19") + ":hold-for-review", SERVICE, "h2", "{\"reviewCaseId\":\"rc-2\"}").andExpect(status().isOk());
        clearReview(pmt("19"), "c2").andExpect(status().isConflict());
        assertThat(state(pmt("19"))).isEqualTo("PENDING_REVIEW");
        assertThat(refused(pmt("19"))).hasSize(2);
        send("/api/v2/payment-orders/" + pmt("19") + ":clear-review", PROCESS, "c4", "{}").andExpect(status().isConflict());
        assertThat(refused(pmt("19"))).as("a call without a case id is recorded too").hasSize(3);
        clearReview(pmt("NO"), "c3").andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("PAYMENT_NOT_FOUND"));
    }

    private static List<Integer> together(Callable<Integer> a, Callable<Integer> b) throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Future<Integer> x = pool.submit(() -> {
                go.await();
                return a.call();
            });
            Future<Integer> y = pool.submit(() -> {
                go.await();
                return b.call();
            });
            go.countDown();
            return List.of(x.get(), y.get());
        }
    }
}
