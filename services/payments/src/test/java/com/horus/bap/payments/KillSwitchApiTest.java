package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasItem;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import com.horus.bap.payments.application.port.in.ControlGate;
import com.horus.bap.payments.application.port.out.KillSwitchStore;
import com.horus.bap.payments.domain.model.TypeKillSwitch;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Kill switch per payment type, operator block, and the operator-session rule (#305, D-101). Linh (op-maker) proposes switching
 * PayNow off; Bao (op-checker) approves; the next order of that type is refused with a plain message, while an order that was
 * already created is not touched. Orders use INTERNAL_TRANSFER as the type under test because it needs no proxy lookup.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false"})
@AutoConfigureMockMvc
class KillSwitchApiTest {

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
    static final String TYPE = "INTERNAL_TRANSFER";
    static final RequestPostProcessor MAKER = OperatorTokens.operator("bank-a", "op-maker");
    static final RequestPostProcessor CHECKER = OperatorTokens.checker("bank-a", "op-checker");
    static final RequestPostProcessor SERVICE = jwt().jwt(j -> j.claim("tenant_id", "bank-a"))
        .authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.write"), new SimpleGrantedAuthority("SCOPE_svc:payments.read"));

    static final RequestPostProcessor CONTROLS = jwt().jwt(j -> j.claim("tenant_id", "bank-a"))
        .authorities(new SimpleGrantedAuthority("SCOPE_payment-controls:write"));

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired ControlGate gate;
    @MockitoSpyBean KillSwitchStore killSwitches;

    @BeforeEach
    void clean() {
        reset(killSwitches);
        jdbc.sql("ALTER TABLE pay_control_audit DISABLE TRIGGER pay_control_audit_no_truncate").update();
        jdbc.sql("TRUNCATE pay_order, pay_payment_block, pay_payment_control, pay_control_audit, pay_kill_switch_change, "
                + "pay_kill_switch, pay_kill_switch_earlier_stop, pay_idempotency, pay_outbox").update();
        jdbc.sql("ALTER TABLE pay_control_audit ENABLE TRIGGER pay_control_audit_no_truncate").update();
    }

    static String order(String paymentId, String partyId) {
        return """
                {"paymentId":"%s","paymentType":"%s","partyId":"%s",
                 "debtorAccount":{"accountId":"100-200001-1","name":"Satish Kumar"},
                 "amount":{"currency":"SGD","amountMinor":25000},
                 "creditor":{"kind":"ACCOUNT","accountNumber":"100-300001-1"},
                 "remittance":{"unstructured":"Dinner"},
                 "uetr":"7c9e6679-7425-40de-944b-e07fc1f90ae7","endToEndId":"E2E-%s"}""".formatted(paymentId, TYPE, partyId, paymentId);
    }

    private ResultActions createOrder(String paymentId, String partyId) throws Exception {
        return mvc.perform(post("/api/v2/payment-orders").with(SERVICE).header("Idempotency-Key", "c-" + paymentId)
            .contentType(MediaType.APPLICATION_JSON).content(order(paymentId, partyId)));
    }

    private String propose(RequestPostProcessor who, String key, boolean off) throws Exception {
        String body = mvc.perform(post("/api/v1/kill-switch-changes").with(who).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"paymentType\":\"" + TYPE + "\",\"killSwitch\":" + off + ",\"reason\":\"Hub outage\"}"))
            .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
            .andExpect(header().string("ETag", "\"1\"")).andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
            .andReturn().getResponse().getContentAsString();
        return com.jayway.jsonpath.JsonPath.read(body, "$.changeId");
    }

    private ResultActions decide(String changeId, String op, RequestPostProcessor who, String key) throws Exception {
        var req = post("/api/v1/kill-switch-changes/" + changeId + ":" + op).with(who).header("Idempotency-Key", key)
            .header("If-Match", "\"1\"");
        if (op.equals("reject")) {
            req = req.contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Not needed\"}");
        }
        return mvc.perform(req).andExpect(openApi().isValid(SPEC));
    }

    private int auditRows(String action) {
        return jdbc.sql("SELECT count(*) FROM pay_control_audit WHERE action = ?").param(action).query(Integer.class).single();
    }

    @Test
    void aSwitchOffNeedsASecondOperatorThenRefusesTheNextOrderAndLeavesTheOrderAlreadyCreated() throws Exception {
        createOrder("pmt_01JD00000000000000000000K1", "C-1001").andExpect(status().isCreated());
        String id = propose(MAKER, "k-1", true);

        // Proposed only: nothing applies, so a new order is still taken.
        createOrder("pmt_01JD00000000000000000000K2", "C-1001").andExpect(status().isCreated());

        decide(id, "approve", MAKER, "a-self").andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        createOrder("pmt_01JD00000000000000000000K3", "C-1001").andExpect(status().isCreated());

        decide(id, "approve", CHECKER, "a-1").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED"))
            .andExpect(header().string("ETag", "\"2\""));

        // The next order of that type is refused with plain words, and no order row is made.
        createOrder("pmt_01JD00000000000000000000K4", "C-1002").andExpect(status().isUnprocessableEntity())
            .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("PAYMENT_TYPE_SUSPENDED"))
            .andExpect(jsonPath("$.detail").value("This payment type is not available right now. Nothing was sent."));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_order WHERE payment_id = 'pmt_01JD00000000000000000000K4'")
            .query(Integer.class).single()).isZero();

        // An order that already exists is not touched.
        mvc.perform(post("/api/v2/payment-orders/pmt_01JD00000000000000000000K1:validate").with(SERVICE)
                .header("Idempotency-Key", "v-1").contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("VALIDATED"));

        mvc.perform(get("/api/v1/kill-switches").with(MAKER)).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.data[0].paymentType").value(TYPE)).andExpect(jsonPath("$.data[0].killSwitch").value(true))
            .andExpect(jsonPath("$.data[0].approvedBy").value("op-checker"));
    }

    @Test
    void switchingTheTypeBackOnNeedsACheckerWhoDidNotAskAndOrdersFlowAgain() throws Exception {
        String off = propose(MAKER, "k-1", true);
        decide(off, "approve", CHECKER, "a-1").andExpect(status().isOk());
        createOrder("pmt_01JD00000000000000000000K1", "C-1001").andExpect(status().isUnprocessableEntity());

        String on = propose(CHECKER, "k-2", false);
        createOrder("pmt_01JD00000000000000000000K2", "C-1001").andExpect(status().isUnprocessableEntity());
        decide(on, "approve", CHECKER, "a-2").andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("FOUR_EYES_REQUIRED"));
        decide(on, "reject", CHECKER, "r-2").andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("FOUR_EYES_REQUIRED"));
        decide(on, "approve", MAKER, "a-3").andExpect(status().isForbidden());
        createOrder("pmt_01JD00000000000000000000K4", "C-1001").andExpect(status().isUnprocessableEntity());
        decide(on, "approve", OperatorTokens.checker("bank-a", "op-checker-2"), "a-4").andExpect(status().isOk());
        createOrder("pmt_01JD00000000000000000000K3", "C-1001").andExpect(status().isCreated());
    }

    /** D-150: another maker is a second person and still not a checker. */
    @Test
    void onlyACheckerDecidesASwitch() throws Exception {
        String id = propose(MAKER, "k-1", true);
        List<RequestPostProcessor> refused = List.of(OperatorTokens.maker("bank-a", "op-maker-2"),
            OperatorTokens.viewer("bank-a", "op-viewer"));
        int n = 0;
        for (RequestPostProcessor who : refused) {
            decide(id, "approve", who, "a-" + n).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
            decide(id, "reject", who, "r-" + n++).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        assertThat(auditRows("TYPE_SWITCH_APPROVED") + auditRows("TYPE_SWITCH_REJECTED")).isZero();
        createOrder("pmt_01JD00000000000000000000K1", "C-1001").andExpect(status().isCreated());

        decide(id, "approve", CHECKER, "a-ok").andExpect(status().isOk());
    }

    @Test
    void aRejectedChangeChangesNothingAndCannotBeApprovedLater() throws Exception {
        String id = propose(MAKER, "k-1", true);
        decide(id, "reject", CHECKER, "r-1").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REJECTED"));
        mvc.perform(post("/api/v1/kill-switch-changes/" + id + ":approve").with(CHECKER).header("Idempotency-Key", "a-9")
                .header("If-Match", "\"2\""))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("KILL_SWITCH_CHANGE_STATE_CONFLICT"));
        createOrder("pmt_01JD00000000000000000000K1", "C-1001").andExpect(status().isCreated());
    }

    @Test
    void aReplayedProposalReturnsTheOriginalAndAnUnknownTypeIsRefused() throws Exception {
        String id = propose(MAKER, "k-1", true);
        mvc.perform(post("/api/v1/kill-switch-changes").with(MAKER).header("Idempotency-Key", "k-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"paymentType\":\"" + TYPE + "\",\"killSwitch\":true,\"reason\":\"Hub outage\"}"))
            .andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"))
            .andExpect(jsonPath("$.changeId").value(id));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_kill_switch_change").query(Integer.class).single()).isEqualTo(1);

        mvc.perform(post("/api/v1/kill-switch-changes").with(MAKER).header("Idempotency-Key", "k-2")
                .contentType(MediaType.APPLICATION_JSON).content("{\"paymentType\":\"TELEPORT\",\"killSwitch\":true,\"reason\":\"x\"}"))
            .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("PAYMENT_TYPE_UNKNOWN"));
    }

    @Test
    void whenTheSwitchCannotBeReadNoOrderIsMadeAndTheAnswerIsUnavailable() throws Exception {
        doThrow(new IllegalStateException("db down")).when(killSwitches).listSwitches(anyString());

        createOrder("pmt_01JD00000000000000000000K1", "C-1001").andExpect(status().isServiceUnavailable())
            .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("PAYMENT_CONTROLS_UNAVAILABLE"));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_order").query(Integer.class).single()).isZero();
    }

    @Test
    void anOperatorBlockRefusesThatCustomerOnlyAndAnotherOperatorApprovesIt() throws Exception {
        String body = mvc.perform(post("/api/v1/payment-blocks").with(MAKER).header("Idempotency-Key", "b-1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"partyId\":\"C-1002\",\"reason\":\"Scam alert\",\"lapseAfterSeconds\":600}"))
            .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC)).andReturn().getResponse().getContentAsString();
        String blockId = com.jayway.jsonpath.JsonPath.read(body, "$.blockId");

        createOrder("pmt_01JD00000000000000000000K1", "C-1002").andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("PAYMENT_BLOCKED"))
            .andExpect(jsonPath("$.detail").value("This payment cannot be made right now. Nothing was sent."));
        createOrder("pmt_01JD00000000000000000000K2", "C-1001").andExpect(status().isCreated());

        mvc.perform(post("/api/v1/payment-blocks/" + blockId + ":approve").with(MAKER).header("Idempotency-Key", "b-a0")
                .header("If-Match", "\"1\""))
            .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("FOUR_EYES_REQUIRED"));
        mvc.perform(post("/api/v1/payment-blocks/" + blockId + ":approve").with(CHECKER).header("Idempotency-Key", "b-a1")
                .header("If-Match", "\"1\"")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED"));
        createOrder("pmt_01JD00000000000000000000K3", "C-1002").andExpect(status().isUnprocessableEntity());

        mvc.perform(post("/api/v1/payment-blocks/" + blockId + ":lift").with(CHECKER).header("Idempotency-Key", "b-l1")
                .header("If-Match", "\"2\"").contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Customer verified\"}"))
            .andExpect(status().isOk());
        createOrder("pmt_01JD00000000000000000000K4", "C-1002").andExpect(status().isCreated());
    }

    @Test
    void everyActionIsAuditedWithItsActorAndTheAuditTrailCannotBeChanged() throws Exception {
        String id = propose(MAKER, "k-1", true);
        decide(id, "approve", CHECKER, "a-1").andExpect(status().isOk());

        List<String> rows = jdbc.sql("SELECT action || ':' || actor FROM pay_control_audit ORDER BY occurred_at, audit_id")
            .query(String.class).list();
        assertThat(rows).containsExactly("TYPE_SWITCH_PROPOSED:op-maker", "TYPE_SWITCH_APPROVED:op-checker");
        assertThat(jdbc.sql("SELECT reason FROM pay_control_audit WHERE action = 'TYPE_SWITCH_APPROVED'").query(String.class).single())
            .contains("INTERNAL_TRANSFER switch off").contains("proposed by op-maker").contains("decided by op-checker");
        assertThat(jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type LIKE 'payments.control.type-switch-%'")
            .query(Integer.class).single()).isEqualTo(2);

        assertThatThrownBy(() -> jdbc.sql("UPDATE pay_control_audit SET actor = 'someone-else'").update())
            .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM pay_control_audit").update()).hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("TRUNCATE pay_control_audit").update()).hasMessageContaining("append-only");
        assertThat(auditRows("TYPE_SWITCH_APPROVED")).isEqualTo(1);
    }

    @Test
    void onlyAnOperatorSessionReachesTheOperatorApi() throws Exception {
        String id = propose(MAKER, "k-1", true);
        String proposal = "{\"paymentType\":\"" + TYPE + "\",\"killSwitch\":true,\"reason\":\"Hub outage\"}";
        List<RequestPostProcessor> refused = List.of(OperatorTokens.customer("bank-a", "C-1001"),
            OperatorTokens.exchanged("bank-a", "C-1001"), OperatorTokens.service("bank-a"), SERVICE,
            OperatorTokens.noRole("bank-a", "op-nobody"));
        int n = 0;
        for (RequestPostProcessor who : refused) {
            String k = "x-" + n++;
            mvc.perform(post("/api/v1/kill-switch-changes").with(who).header("Idempotency-Key", k)
                .contentType(MediaType.APPLICATION_JSON).content(proposal)).andExpect(status().isForbidden());
            mvc.perform(post("/api/v1/kill-switch-changes/" + id + ":approve").with(who).header("Idempotency-Key", k)
                .header("If-Match", "\"1\"")).andExpect(status().isForbidden());
            mvc.perform(get("/api/v1/kill-switches").with(who)).andExpect(status().isForbidden());
            mvc.perform(get("/api/v1/kill-switch-changes").with(who)).andExpect(status().isForbidden());
            mvc.perform(post("/api/v1/payment-blocks").with(who).header("Idempotency-Key", k)
                .contentType(MediaType.APPLICATION_JSON).content("{\"partyId\":\"C-1002\",\"reason\":\"x\"}"))
                .andExpect(status().isForbidden());
            mvc.perform(get("/api/v1/payment-blocks").with(who)).andExpect(status().isForbidden());
            mvc.perform(get("/api/v1/payment-control-audits").with(who)).andExpect(status().isForbidden());
        }
        assertThat(jdbc.sql("SELECT count(*) FROM pay_kill_switch_change").query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM pay_payment_block").query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM pay_kill_switch").query(Integer.class).single()).isZero();
    }

    /** The names each kind of payment is known by, the one its orders are sent under first (#650). */
    static final Map<String, Set<String>> NAMES = Map.of(
        "INTERNAL_TRANSFER", Set.of("INTERNAL_TRANSFER", "OWN_TRANSFER", "SG_INTERNAL_OWN"),
        "SG_FAST_ACCOUNT", Set.of("SG_FAST_ACCOUNT", "SG_FAST"),
        "SG_BILL", Set.of("SG_BILL", "BILL_PAYMENT"),
        "SG_P2P", Set.of("SG_P2P"),
        "SG_FAMILY_ALLOWANCE", Set.of("SG_FAMILY_ALLOWANCE"),
        "SG_XB_PAYNOW", Set.of("SG_XB_PAYNOW"),
        "SG_SWIFT_OUT", Set.of("SG_SWIFT_OUT"));

    /** A switch as an earlier release stored it: under the name the operator picked. */
    private void stored(String type, boolean off, String changeId, String at) {
        killSwitches.upsertSwitch(new TypeKillSwitch("bank-a", type, off, "Hub outage", changeId, "op-maker", "op-checker", Instant.parse(at)));
    }

    private void stored(String type, String changeId, String reason) {
        killSwitches.upsertSwitch(new TypeKillSwitch("bank-a", type, true, reason, changeId, "op-maker", "op-checker",
            Instant.parse("2026-12-01T00:00:00Z")));
    }

    /** Stops the type through the API with two operators and answers the change id. */
    private String stopFor(String reason, String key) throws Exception {
        String id = changeIdOf(mvc.perform(post("/api/v1/kill-switch-changes").with(MAKER).header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"paymentType\":\"" + TYPE + "\",\"killSwitch\":true,\"reason\":\"" + reason + "\"}")).andExpect(status().isCreated()));
        decide(id, "approve", CHECKER, "a-" + key).andExpect(status().isOk());
        return id;
    }

    private boolean stops(String orderType) {
        return gate.refusal("bank-a", "C-1001", orderType).map(r -> r.code().equals("PAYMENT_TYPE_SUSPENDED")).orElse(false);
    }

    private ResultActions proposeType(String type, boolean off, String key) throws Exception {
        return mvc.perform(post("/api/v1/kill-switch-changes").with(MAKER).header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"paymentType\":\"" + type + "\",\"killSwitch\":" + off + ",\"reason\":\"Hub outage\"}")).andExpect(openApi().isValid(SPEC));
    }

    private static String changeIdOf(ResultActions answer) throws Exception {
        return com.jayway.jsonpath.JsonPath.read(answer.andReturn().getResponse().getContentAsString(), "$.changeId");
    }

    @Test
    void aSwitchStoredUnderAnyNameStopsEveryOrderOfThatKindAndNoOther() {
        NAMES.forEach((sentAs, names) -> names.forEach(name -> {
            jdbc.sql("TRUNCATE pay_kill_switch").update();
            stored(name, true, "ksc_old", "2026-12-01T00:00:00Z");
            NAMES.forEach((other, otherNames) -> otherNames.forEach(order ->
                assertThat(stops(order)).as("switch on %s, order of %s", name, order).isEqualTo(other.equals(sentAs))));
        }));
    }

    @Test
    void offWinsWhenTwoNamesAreStoredWhicheverIsNewer() throws Exception {
        stored("SG_FAST", true, "ksc_off", "2026-12-01T00:00:00Z");
        stored("SG_FAST_ACCOUNT", false, "ksc_on", "2026-12-02T00:00:00Z");
        assertThat(stops("SG_FAST_ACCOUNT")).isTrue();

        // The operator sees one row for the type, the one that stops it.
        mvc.perform(get("/api/v1/kill-switches").with(MAKER)).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.data.length()").value(1))
            .andExpect(jsonPath("$.data[0].paymentType").value("SG_FAST_ACCOUNT"))
            .andExpect(jsonPath("$.data[0].killSwitch").value(true))
            .andExpect(jsonPath("$.data[0].changeId").value("ksc_off"));
    }

    @Test
    void switchingOnAgainClearsEveryNameSoNoHiddenSwitchStays() throws Exception {
        stored("SG_FAST", true, "ksc_old", "2026-12-01T00:00:00Z");
        stored("SG_FAST_ACCOUNT", true, "ksc_new", "2026-12-02T00:00:00Z");
        stored("SG_P2P", true, "ksc_p2p", "2026-12-02T00:00:00Z");
        killSwitches.upsertSwitch(new TypeKillSwitch("bank-b", "SG_FAST", true, "Hub outage", "ksc_b", "op-maker", "op-checker",
            Instant.parse("2026-12-01T00:00:00Z")));

        // The operator asks under the older name; the request carries the name the switch is kept under.
        String id = changeIdOf(proposeType(" SG_FAST ", false, "k-on").andExpect(status().isCreated())
            .andExpect(jsonPath("$.paymentType").value("SG_FAST_ACCOUNT")));
        assertThat(stops("SG_FAST_ACCOUNT")).isTrue();
        decide(id, "approve", CHECKER, "a-on").andExpect(status().isOk());

        assertThat(stops("SG_FAST_ACCOUNT")).isFalse();
        assertThat(jdbc.sql("SELECT payment_type || ':' || switch_off FROM pay_kill_switch WHERE tenant_id = 'bank-a' ORDER BY payment_type")
            .query(String.class).list()).containsExactly("SG_FAST_ACCOUNT:false", "SG_P2P:true");
        assertThat(jdbc.sql("SELECT switch_off FROM pay_kill_switch WHERE tenant_id = 'bank-b'").query(Boolean.class).single()).isTrue();
    }

    @Test
    void aRequestMadeBeforeTheFixUnderAnOlderNameStillAppliesToTheRightType() throws Exception {
        String id = changeIdOf(proposeType("SG_FAST_ACCOUNT", true, "k-1").andExpect(status().isCreated()));
        jdbc.sql("UPDATE pay_kill_switch_change SET payment_type = 'SG_FAST'").update();

        mvc.perform(get("/api/v1/kill-switch-changes?status=PENDING_APPROVAL").with(CHECKER)).andExpect(status().isOk())
            .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.data[0].paymentType").value("SG_FAST_ACCOUNT"));
        decide(id, "approve", CHECKER, "a-1").andExpect(status().isOk()).andExpect(jsonPath("$.paymentType").value("SG_FAST_ACCOUNT"));
        assertThat(stops("SG_FAST_ACCOUNT")).isTrue();
    }

    @Test
    void aTypeNoOrderUsesIsRefusedAndNothingIsSaved() throws Exception {
        proposeType("SG_INTERNAL_THIRD_PARTY", true, "k-1").andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("PAYMENT_TYPE_UNKNOWN"));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_kill_switch_change").query(Integer.class).single()).isZero();

        // One that was already waiting cannot be approved, only rejected; one already in force is not shown as stopping something.
        String id = changeIdOf(proposeType("SG_P2P", true, "k-2").andExpect(status().isCreated()));
        jdbc.sql("UPDATE pay_kill_switch_change SET payment_type = 'SG_INTERNAL_THIRD_PARTY'").update();
        decide(id, "approve", CHECKER, "a-1").andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("PAYMENT_TYPE_UNKNOWN"));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_kill_switch").query(Integer.class).single()).isZero();
        decide(id, "reject", CHECKER, "r-1").andExpect(status().isOk());
        stored("SG_INTERNAL_THIRD_PARTY", true, "ksc_old", "2026-12-01T00:00:00Z");
        mvc.perform(get("/api/v1/kill-switches").with(MAKER)).andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void theServerNamesEachTypeASwitchCanBeSetOnOnce() throws Exception {
        String body = mvc.perform(get("/api/v1/kill-switches").with(MAKER)).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
            .andReturn().getResponse().getContentAsString();
        List<String> offered = com.jayway.jsonpath.JsonPath.read(body, "$.paymentTypes");
        assertThat(offered).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(NAMES.keySet());
    }

    @Test
    void everyStopOfATypeIsShownToTheApproverAndRecordedWhenTheTypeResumes() throws Exception {
        stored("OWN_TRANSFER", "ksc_fraud", "Fraud case 77");
        stored("INTERNAL_TRANSFER", "ksc_maint", "Core maintenance");

        mvc.perform(get("/api/v1/kill-switches").with(CHECKER)).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.data.length()").value(1))
            .andExpect(jsonPath("$.data[0].stops[*].changeId", containsInAnyOrder("ksc_fraud", "ksc_maint")))
            .andExpect(jsonPath("$.data[0].stops[*].reason", containsInAnyOrder("Fraud case 77", "Core maintenance")))
            .andExpect(jsonPath("$.data[0].stops[0].approvedBy").value("op-checker"));

        String id = changeIdOf(proposeType(TYPE, false, "k-on").andExpect(status().isCreated())
            .andExpect(jsonPath("$.liftsChangeIds", containsInAnyOrder("ksc_fraud", "ksc_maint"))));
        decide(id, "approve", CHECKER, "a-on").andExpect(status().isOk());
        assertThat(stops(TYPE)).isFalse();

        // The audit row and the event name each stop that went, in fields of their own and under the name it was stored with.
        mvc.perform(get("/api/v1/payment-control-audits").with(CHECKER)).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.data[?(@.action == 'TYPE_SWITCH_APPROVED')].replacedSwitches[*].changeId",
                containsInAnyOrder("ksc_fraud", "ksc_maint")))
            .andExpect(jsonPath("$.data[?(@.action == 'TYPE_SWITCH_APPROVED')].replacedSwitches[?(@.changeId == 'ksc_fraud')].paymentType")
                .value("OWN_TRANSFER"))
            .andExpect(jsonPath("$.data[?(@.action == 'TYPE_SWITCH_APPROVED')].replacedSwitches[?(@.changeId == 'ksc_fraud')].reason")
                .value("Fraud case 77"))
            .andExpect(jsonPath("$.data[?(@.action == 'TYPE_SWITCH_APPROVED')].replacedSwitches[?(@.changeId == 'ksc_fraud')].killSwitch")
                .value(true));
        assertThat(jdbc.sql("SELECT payload::text FROM pay_outbox WHERE event_type = 'payments.control.type-switch-approved.v1'")
            .query(String.class).single()).contains("replacedSwitches", "ksc_fraud", "OWN_TRANSFER", "Fraud case 77", "ksc_maint");
    }

    @Test
    void aSecondStopOfTheSameTypeKeepsTheFirstUntilTheTypeResumes() throws Exception {
        String fraud = stopFor("Fraud case 77", "k-1");
        String maintenance = stopFor("Core maintenance", "k-2");

        mvc.perform(get("/api/v1/kill-switches").with(CHECKER)).andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.data[0].changeId").value(maintenance))
            .andExpect(jsonPath("$.data[0].stops[*].changeId", containsInAnyOrder(fraud, maintenance)))
            .andExpect(jsonPath("$.data[0].stops[*].reason", containsInAnyOrder("Fraud case 77", "Core maintenance")));

        String on = changeIdOf(proposeType(TYPE, false, "k-on").andExpect(jsonPath("$.liftsChangeIds", containsInAnyOrder(fraud, maintenance))));
        decide(on, "approve", CHECKER, "a-on").andExpect(status().isOk());
        assertThat(stops(TYPE)).isFalse();
        mvc.perform(get("/api/v1/kill-switches").with(CHECKER)).andExpect(jsonPath("$.data[0].killSwitch").value(false))
            .andExpect(jsonPath("$.data[0].stops.length()").value(0));

        // A later stop starts from nothing: the lifted ones do not come back.
        String later = stopFor("Hub outage", "k-3");
        mvc.perform(get("/api/v1/kill-switches").with(CHECKER)).andExpect(jsonPath("$.data[0].stops.length()").value(1))
            .andExpect(jsonPath("$.data[0].stops[0].changeId").value(later));
    }

    /** The previous release resumes a type without the table of earlier stops; its rows must not come back with the next stop. */
    @Test
    void aStopLeftBehindByAResumeOnThePreviousReleaseStaysLifted() throws Exception {
        stopFor("Fraud case 77", "k-1");
        stopFor("Core maintenance", "k-2");
        jdbc.sql("UPDATE pay_kill_switch SET switch_off = false, change_id = 'ksc_rollback'").update();

        proposeType(TYPE, false, "k-on").andExpect(status().isCreated()).andExpect(jsonPath("$.liftsChangeIds.length()").value(0));
        String later = stopFor("Hub outage", "k-3");

        mvc.perform(get("/api/v1/kill-switches").with(CHECKER)).andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.data[0].stops.length()").value(1)).andExpect(jsonPath("$.data[0].stops[0].changeId").value(later));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_kill_switch_earlier_stop").query(Integer.class).single()).isZero();
    }

    @Test
    void aResumeRequestCannotLiftAStopItDidNotName() throws Exception {
        stopFor("Core maintenance", "k-1");
        String resume = changeIdOf(proposeType(TYPE, false, "k-on"));
        String fraud = stopFor("Fraud case 77", "k-2");

        decide(resume, "approve", CHECKER, "a-on").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("KILL_SWITCH_CHANGED"));
        assertThat(stops(TYPE)).isTrue();
        assertThat(jdbc.sql("SELECT status FROM pay_kill_switch_change WHERE change_id = ?").param(resume).query(String.class).single())
            .isEqualTo("PENDING_APPROVAL");
        mvc.perform(get("/api/v1/kill-switches").with(CHECKER)).andExpect(jsonPath("$.data[0].stops.length()").value(2));

        // The old request can be sent back, and a new one names both stops.
        decide(resume, "reject", CHECKER, "r-on").andExpect(status().isOk());
        String again = changeIdOf(proposeType(TYPE, false, "k-on2").andExpect(jsonPath("$.liftsChangeIds", hasItem(fraud))));
        decide(again, "approve", CHECKER, "a-on2").andExpect(status().isOk());
        assertThat(stops(TYPE)).isFalse();
    }

    @Test
    void aResumeRequestMadeBeforeStopsWereNamedCannotLiftOne() throws Exception {
        stopFor("Core maintenance", "k-1");
        String resume = changeIdOf(proposeType(TYPE, false, "k-on"));
        jdbc.sql("UPDATE pay_kill_switch_change SET lifts = DEFAULT WHERE change_id = ?").param(resume).update();

        decide(resume, "approve", CHECKER, "a-on").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("KILL_SWITCH_CHANGED"));
        assertThat(stops(TYPE)).isTrue();
    }

    @Test
    void aStopApprovedAtTheSameMomentAsAResumeIsNeverLost() throws Exception {
        for (int round = 0; round < 15; round++) {
            stopFor("Core maintenance", "k-" + round);
            String resume = changeIdOf(proposeType(TYPE, false, "on-" + round));
            String fraud = changeIdOf(proposeType(TYPE, true, "off-" + round));
            String key = "-" + round;
            var both = List.of(CompletableFuture.supplyAsync(() -> approveStatus(resume, "a-on" + key)),
                CompletableFuture.supplyAsync(() -> approveStatus(fraud, "a-off" + key)));
            int resumed = both.get(0).join();
            assertThat(both.get(1).join()).as("the stop, round %d", round).isEqualTo(200);

            // Resumed first or refused: either way the newer stop is in force afterwards.
            assertThat(resumed).as("the resume, round %d", round).isIn(200, 409);
            assertThat(stops(TYPE)).as("round %d", round).isTrue();
        }
    }

    private int approveStatus(String changeId, String key) {
        try {
            return mvc.perform(post("/api/v1/kill-switch-changes/" + changeId + ":approve").with(CHECKER).header("Idempotency-Key", key)
                .header("If-Match", "\"1\"")).andReturn().getResponse().getStatus();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void anOrderOfATypeThatIsNotSentIsRefused() throws Exception {
        mvc.perform(post("/api/v2/payment-orders").with(SERVICE).header("Idempotency-Key", "c-1").contentType(MediaType.APPLICATION_JSON)
                .content(order("pmt_01JD00000000000000000000K1", "C-1001").replace(TYPE, "SG_INTERNAL_THIRD_PARTY")))
            .andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.code").value("PAYMENT_TYPE_INACTIVE"));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_order").query(Integer.class).single()).isZero();
    }

    /** An operator block as an earlier release stored it: under the name it was sent with, already approved. */
    private void storedBlock(String blockId, String partyId, String type) {
        jdbc.sql("INSERT INTO pay_payment_block (tenant_id, block_id, party_id, payment_type, status, reason, created_by, created_at, "
                + "expires_at, approved_by, approved_at, version) VALUES ('bank-a', ?, ?, ?, 'APPROVED', 'Scam alert', 'op-maker', now(), "
                + "now() + interval '1 hour', 'op-checker', now(), 2)").params(blockId, partyId, type).update();
    }

    private boolean blocks(String partyId, String orderType) {
        return gate.refusal("bank-a", partyId, orderType).map(r -> r.code().equals("PAYMENT_BLOCKED")).orElse(false);
    }

    private ResultActions proposeBlock(String partyId, String type, String key) throws Exception {
        return mvc.perform(post("/api/v1/payment-blocks").with(MAKER).header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
            .content("{\"partyId\":\"" + partyId + "\",\"paymentType\":\"" + type + "\",\"reason\":\"Scam alert\",\"lapseAfterSeconds\":600}")).andExpect(openApi().isValid(SPEC));
    }

    private ResultActions decideBlock(String blockId, String op, String version, String key) throws Exception {
        var req = post("/api/v1/payment-blocks/" + blockId + ":" + op).with(CHECKER).header("Idempotency-Key", key)
            .header("If-Match", "\"" + version + "\"");
        if (op.equals("lift")) {
            req = req.contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Customer verified\"}");
        }
        return mvc.perform(req).andExpect(openApi().isValid(SPEC));
    }

    private static String blockIdOf(ResultActions answer) throws Exception {
        return com.jayway.jsonpath.JsonPath.read(answer.andReturn().getResponse().getContentAsString(), "$.blockId");
    }

    @Test
    void aBlockStoredUnderAnyNameStopsEveryOrderOfThatKindForThatCustomerOnly() throws Exception {
        for (var kind : NAMES.entrySet()) {
            for (String name : kind.getValue()) {
                jdbc.sql("TRUNCATE pay_payment_block").update();
                storedBlock("blk_old", "C-1001", name);
                NAMES.forEach((other, otherNames) -> otherNames.forEach(order -> {
                    assertThat(blocks("C-1001", order)).as("block on %s, order of %s", name, order).isEqualTo(other.equals(kind.getKey()));
                    assertThat(blocks("C-1002", order)).as("another customer, order of %s", order).isFalse();
                }));
                // The control check of the customer gives the same answer as the order.
                mvc.perform(post("/api/v1/payment-controls/C-1001:evaluate").with(SERVICE).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"paymentType\":\"" + kind.getKey() + "\"}"))
                    .andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                    .andExpect(jsonPath("$.code").value("PAYMENT_BLOCKED"));
            }
        }
    }

    @Test
    void aBlockCanBeSetOnEachTypeTheServerOffersAndIsKeptUnderTheNameOrdersAreSentUnder() throws Exception {
        String body = mvc.perform(get("/api/v1/kill-switches").with(MAKER)).andReturn().getResponse().getContentAsString();
        List<String> offered = com.jayway.jsonpath.JsonPath.read(body, "$.paymentTypes");
        for (String type : offered) {
            for (String name : NAMES.get(type)) {
                jdbc.sql("TRUNCATE pay_payment_block").update();
                proposeBlock("C-1001", " " + name + " ", "b-" + name).andExpect(status().isCreated())
                    .andExpect(jsonPath("$.orderPaymentType").value(type));
                assertThat(blocks("C-1001", type)).as("block proposed on %s", name).isTrue();
            }
        }
    }

    @Test
    void theApproverReadsAnOlderBlockUnderTheNameOfThePaymentsItStops() throws Exception {
        String id = blockIdOf(proposeBlock("C-1001", "SG_FAST_ACCOUNT", "b-1").andExpect(status().isCreated()));
        jdbc.sql("UPDATE pay_payment_block SET payment_type = 'SG_FAST'").update();

        mvc.perform(get("/api/v1/payment-blocks").with(CHECKER)).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.data[0].orderPaymentType").value("SG_FAST_ACCOUNT"));
        mvc.perform(get("/api/v1/payment-blocks/" + id).with(CHECKER)).andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.orderPaymentType").value("SG_FAST_ACCOUNT"));
        decideBlock(id, "approve", "1", "b-a").andExpect(status().isOk()).andExpect(jsonPath("$.orderPaymentType").value("SG_FAST_ACCOUNT"));
        assertThat(blocks("C-1001", "SG_FAST_ACCOUNT")).isTrue();
    }

    /** What every answer with a block says of its type: the name the contract lists, or null for none, and the name orders are sent under. */
    private void answersTheBlockAs(String proposedOn, String listed, String sentAs) throws Exception {
        String type = proposedOn == null ? "" : "\"paymentType\":\"" + proposedOn + "\",";
        String key = "b-" + proposedOn;
        var created = mvc.perform(post("/api/v1/payment-blocks").with(MAKER).header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content("{\"partyId\":\"C-1001\"," + type + "\"reason\":\"Scam alert\",\"lapseAfterSeconds\":600}"))
            .andExpect(status().isCreated());
        String id = blockIdOf(created);
        named(created, "$", listed, sentAs);
        named(mvc.perform(get("/api/v1/payment-blocks").with(CHECKER)), "$.data[0]", listed, sentAs);
        named(mvc.perform(get("/api/v1/payment-blocks/" + id).with(CHECKER)), "$", listed, sentAs);
        named(mvc.perform(get("/api/v1/payment-controls/C-1001").with(SERVICE)), "$.activeBlocks[0]", listed, sentAs);
        named(mvc.perform(put("/api/v1/payment-controls/C-1001").with(CONTROLS).header("If-Match", "\"0\"").contentType(MediaType.APPLICATION_JSON)
            .content("{\"killSwitch\":false}")), "$.activeBlocks[0]", listed, sentAs);
        named(decideBlock(id, "approve", "1", key + "-a"), "$", listed, sentAs);
        named(decideBlock(id, "lift", "2", key + "-l"), "$", listed, sentAs);
    }

    private static void named(ResultActions answer, String at, String listed, String sentAs) throws Exception {
        answer.andExpect(status().is2xxSuccessful()).andExpect(openApi().isValid(SPEC))
            .andExpect(listed == null ? jsonPath(at + ".paymentType").doesNotExist() : jsonPath(at + ".paymentType").value(listed))
            .andExpect(sentAs == null ? jsonPath(at + ".orderPaymentType").doesNotExist() : jsonPath(at + ".orderPaymentType").value(sentAs));
    }

    @Test
    void aBlockOnPayAnyoneIsAnsweredWithItsListedNameAndTheNameOrdersAreSentUnder() throws Exception {
        answersTheBlockAs("SG_FAST_ACCOUNT", "SG_FAST", "SG_FAST_ACCOUNT");
    }

    @Test
    void aBlockOnPayNowIsAnsweredWithBothFieldsAlthoughTheNamesAreTheSame() throws Exception {
        answersTheBlockAs("SG_P2P", "SG_P2P", "SG_P2P");
    }

    @Test
    void aBlockOnTheFamilyAllowanceIsNeverAnsweredAsABlockOnEveryType() throws Exception {
        answersTheBlockAs("SG_FAMILY_ALLOWANCE", null, "SG_FAMILY_ALLOWANCE");
    }

    @Test
    void aBlockOnOverseasPayNowIsNeverAnsweredAsABlockOnEveryType() throws Exception {
        answersTheBlockAs("SG_XB_PAYNOW", null, "SG_XB_PAYNOW");
    }

    @Test
    void aBlockOnOverseasTransfersIsNeverAnsweredAsABlockOnEveryType() throws Exception {
        answersTheBlockAs("SG_SWIFT_OUT", null, "SG_SWIFT_OUT");
    }

    @Test
    void onlyABlockOnEveryTypeHasNeitherField() throws Exception {
        answersTheBlockAs(null, null, null);
    }

    @Test
    void liftingABlockLeavesNoHiddenOne() throws Exception {
        storedBlock("blk_00000000000000000000000OLD", "C-1001", "SG_FAST");
        String id = blockIdOf(proposeBlock("C-1001", "SG_FAST_ACCOUNT", "b-1").andExpect(status().isCreated()));

        // Each block has its own reason and its own two people, so lifting one leaves the other: in force, and shown as what it stops.
        decideBlock(id, "lift", "1", "b-l1").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("LIFTED"));
        assertThat(blocks("C-1001", "SG_FAST_ACCOUNT")).isTrue();
        String body = mvc.perform(get("/api/v1/payment-blocks?partyId=C-1001").with(CHECKER)).andExpect(openApi().isValid(SPEC)).andReturn().getResponse().getContentAsString();
        List<String> left = com.jayway.jsonpath.JsonPath.read(body, "$.data[?(@.status=='APPROVED' && @.orderPaymentType=='SG_FAST_ACCOUNT')].blockId");
        assertThat(left).containsExactly("blk_00000000000000000000000OLD");

        decideBlock("blk_00000000000000000000000OLD", "lift", "2", "b-l2").andExpect(status().isOk());
        assertThat(blocks("C-1001", "SG_FAST_ACCOUNT")).isFalse();
        assertThat(blocks("C-1001", "SG_FAST")).isFalse();
    }

    @Test
    void aBlockOnATypeNoOrderUsesIsRefusedAndNothingIsSaved() throws Exception {
        for (String type : List.of("SG_INTERNAL_THIRD_PARTY", "SG_FASTT")) {
            proposeBlock("C-1001", type, "b-" + type).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("PAYMENT_TYPE_UNKNOWN"));
        }
        assertThat(jdbc.sql("SELECT count(*) FROM pay_payment_block").query(Integer.class).single()).isZero();

        // One that was already waiting cannot be approved, only lifted.
        String id = blockIdOf(proposeBlock("C-1001", "SG_P2P", "b-1").andExpect(status().isCreated()));
        jdbc.sql("UPDATE pay_payment_block SET payment_type = 'SG_FASTT'").update();
        decideBlock(id, "approve", "1", "b-a").andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("PAYMENT_TYPE_UNKNOWN"));
        assertThat(jdbc.sql("SELECT status FROM pay_payment_block").query(String.class).single()).isEqualTo("PENDING_APPROVAL");
        decideBlock(id, "lift", "1", "b-l").andExpect(status().isOk());
    }
}
