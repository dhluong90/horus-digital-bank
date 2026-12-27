package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.CoreEntries;
import com.horus.bap.payments.application.port.out.CoreHolds;
import com.horus.bap.payments.application.port.out.HubOrderReports;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.PaymentHub.Acknowledged;
import com.horus.bap.payments.application.port.out.PaymentHub.StatusAnswer;
import com.horus.bap.payments.domain.model.AccountFacts;
import com.horus.bap.payments.domain.model.ops.HubReport;
import com.horus.bap.payments.domain.model.ops.MatchEngine;
import com.horus.bap.payments.domain.model.v2.HubStatus;
import com.horus.bap.payments.domain.model.v2.HubUpdate;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Repair, trace and match (#328 to #330) against a real PostgreSQL and the OpenAPI contract. Tan Wei Ming (C-1001) pays SGD 250.00; the hub
 * does not answer, the order becomes UNKNOWN, Aisha (maker) finds out from the hub that it settled, and Daniel (checker) approves. The hub
 * stub counts submissions: repair never sends an order again.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false"})
@AutoConfigureMockMvc
class OpsApiTest {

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
    static final String TENANT = "bank-a";
    static final String P1 = "pmt_01JD00000000000000000000M5";
    static final String LIM = "lim_01JD00000000000000000000M5";
    static final String E2E = "E2E01JD00000000000000000000M5";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired javax.sql.DataSource dataSource;
    @MockitoBean PaymentHub hub;
    @MockitoBean HubOrderReports reports;
    @MockitoBean CoreHolds holds;
    @MockitoBean CoreAccounts core;
    @MockitoBean CoreEntries entries;

    private int keys;

    @BeforeEach
    void clean() {
        jdbc.sql("ALTER TABLE pay_repair_audit DISABLE TRIGGER ALL").update();
        jdbc.sql("ALTER TABLE pay_ops_audit DISABLE TRIGGER ALL").update();
        jdbc.sql("ALTER TABLE pay_recon_audit DISABLE TRIGGER ALL").update();
        jdbc.sql("ALTER TABLE pay_callback_hold_audit DISABLE TRIGGER ALL").update();
        jdbc.sql("TRUNCATE pay_callback_hold_audit, pay_order, pay_idempotency, pay_outbox, pay_hub_inbox, pay_repair_case, pay_repair_hub_check, pay_repair_audit, "
                + "pay_rule_decision, pay_ops_audit, pay_match_run, pay_match_item, pay_money_case, pay_recon_audit, pay_alert, "
                + "pay_limit_counter, pay_limit_reservation").update();
        jdbc.sql("ALTER TABLE pay_callback_hold_audit ENABLE TRIGGER ALL").update();
        jdbc.sql("ALTER TABLE pay_repair_audit ENABLE TRIGGER ALL").update();
        jdbc.sql("ALTER TABLE pay_ops_audit ENABLE TRIGGER ALL").update();
        jdbc.sql("ALTER TABLE pay_recon_audit ENABLE TRIGGER ALL").update();
        reset(hub, reports, holds, core, entries);
        when(core.facts(eq(TENANT), anyString())).thenReturn(Optional.of(new AccountFacts("100-200001-1", "C-1001", "SAVINGS", "SGD",
                "ACTIVE", List.of())));
    }

    // ---- people ----------------------------------------------------------------------------------------------------

    static RequestPostProcessor person(String tenant, String who, String role, String... scopes) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant).subject(who).claim("azp", "payments-operator").claim("preferred_username", who)
                .claim("realm_access", Map.of("roles", List.of("payments-operator", role))))
                .authorities(java.util.Arrays.stream(scopes).map(SimpleGrantedAuthority::new).toArray(SimpleGrantedAuthority[]::new));
    }

    static RequestPostProcessor aisha() {
        return person(TENANT, "aisha", "payments-ops-maker", "SCOPE_svc:payments.ops.read", "SCOPE_svc:payments.ops.make");
    }

    static RequestPostProcessor ben() {
        return person(TENANT, "ben", "payments-ops-maker", "SCOPE_svc:payments.ops.read", "SCOPE_svc:payments.ops.make");
    }

    static RequestPostProcessor daniel() {
        return person(TENANT, "daniel", "payments-ops-checker", "SCOPE_svc:payments.ops.read", "SCOPE_svc:payments.ops.check");
    }

    static RequestPostProcessor mei() {
        return person(TENANT, "mei", "payments-ops-viewer", "SCOPE_svc:payments.ops.read");
    }

    static RequestPostProcessor process() {
        return jwt().jwt(j -> j.claim("tenant_id", TENANT)).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.write"));
    }

    /** payment-process-svc as the realm issues it: the narrow trace-write scope plus svc:on-behalf, which it also holds (#332). */
    static RequestPostProcessor traceWriter() {
        return jwt().jwt(j -> j.claim("tenant_id", TENANT)).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.trace-write"),
                new SimpleGrantedAuthority("SCOPE_svc:payments.write"), new SimpleGrantedAuthority("SCOPE_svc:on-behalf"));
    }

    static RequestPostProcessor service() {
        return process();
    }

    // ---- an UNKNOWN order ------------------------------------------------------------------------------------------

    private ResultActions order(String op, String body) throws Exception {
        var req = post("/api/v2/payment-orders/" + P1 + op).with(service()).header("Idempotency-Key", "k" + keys++);
        if (body != null) {
            req = req.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(req);
    }

    private static HubUpdate update(HubStatus s, String ref) {
        return new HubUpdate(s, ref, null, null, Instant.now(), 1L, null);
    }

    /** Sent to the hub, then the outcome is lost: the order is UNKNOWN and a repair case opens by itself. */
    private void unknownOrder() throws Exception {
        mvc.perform(post("/api/v2/payment-orders").with(service()).header("Idempotency-Key", "c" + keys++).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"paymentId":"%s","paymentType":"OWN_TRANSFER","partyId":"C-1001",
                         "debtorAccount":{"accountId":"100-200001-1","name":"Tan Wei Ming"},
                         "amount":{"currency":"SGD","amountMinor":25000},
                         "creditor":{"kind":"ACCOUNT","accountNumber":"0123456789"},
                         "remittance":{"unstructured":"Savings to current"},
                         "uetr":"7c9e6679-7425-40de-944b-e07fc1f90ae7","endToEndId":"%s"}""".formatted(P1, E2E)))
                .andExpect(status().isCreated());
        order(":validate", "{\"creditorDisplayName\":\"T** W** M***\"}").andExpect(status().isOk());
        order(":authorise", "{\"limitReservationId\":\"" + LIM + "\"}").andExpect(status().isOk());
        when(hub.submit(eq(TENANT), any())).thenReturn(new Acknowledged(update(HubStatus.ACCP, "HUB-77")));
        order(":submit-to-hub", null).andExpect(status().isOk());
        order(":mark-status-unknown", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UNKNOWN"));
        reset(hub);
    }

    private String caseId() {
        return jdbc.sql("SELECT case_id FROM pay_repair_case WHERE payment_id = ? ORDER BY opened_at DESC LIMIT 1").param(P1).query(String.class).single();
    }

    private ResultActions repair(String who, String verb, String body) throws Exception {
        return repair(who, verb, body, null);
    }

    private ResultActions repair(String who, String verb, String body, Long readVersion) throws Exception {
        var req = post("/api/v1/repair-cases/" + caseId() + ":" + verb).header("Idempotency-Key", "r" + keys++);
        if (body != null) {
            req = req.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        if (readVersion != null) {
            req = req.header("If-Match", "\"" + readVersion + "\"");
        }
        return mvc.perform(req.with(switch (who) {
            case "aisha" -> aisha();
            case "ben" -> ben();
            case "daniel" -> daniel();
            default -> mei();
        })).andExpect(openApi().isValid(SPEC));
    }

    private void hubSays(HubStatus s, String ref) {
        when(hub.status(TENANT, E2E)).thenReturn(new StatusAnswer(update(s, ref), s == HubStatus.ACSC, true));
    }

    private String latestCheck() {
        return jdbc.sql("SELECT check_id FROM pay_repair_hub_check ORDER BY checked_at DESC LIMIT 1").query(String.class).single();
    }

    private String orderStatus() {
        return jdbc.sql("SELECT status FROM pay_order WHERE payment_id = ?").param(P1).query(String.class).single();
    }

    // ---- #328 repair -----------------------------------------------------------------------------------------------

    @Test
    void anUnknownOrderIsResolvedAsSettledFromTheHubAnswerAndApprovedByASecondPerson() throws Exception {
        unknownOrder();
        // As the payment process leaves it: the payee is the name typed with the account number, and no checked name is stored (#723).
        jdbc.sql("UPDATE pay_order SET creditor_display_name = NULL, creditor = creditor || '{\"name\":\"Lim Mei Ling\"}'::jsonb").update();
        mvc.perform(get("/api/v1/repair-cases?status=OPEN").with(aisha())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data[0].paymentId").value(P1)).andExpect(jsonPath("$.data[0].kind").value("UNKNOWN_OUTCOME"));

        // A checker cannot claim; a viewer cannot claim.
        repair("daniel", "claim", null).andExpect(status().isForbidden());
        repair("mei", "claim", null).andExpect(status().isForbidden());
        repair("aisha", "claim", null).andExpect(status().isOk()).andExpect(jsonPath("$.claimedBy").value("aisha"));
        // The lease is held: another maker is refused.
        repair("ben", "claim", null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REPAIR_CASE_HELD"));

        // The maker cannot type "settled": without a hub answer there is nothing to rest on.
        repair("aisha", "prepare", "{\"action\":\"RESOLVE_SETTLED\"}").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("HUB_EVIDENCE_REQUIRED"));
        // The hub is still working on it: that does not support "settled" either.
        hubSays(HubStatus.ACCP, "HUB-77");
        repair("aisha", "check-hub", null).andExpect(status().isOk()).andExpect(jsonPath("$.hubStatus").value("ACCP"));
        repair("aisha", "prepare", "{\"action\":\"RESOLVE_SETTLED\",\"hubCheckId\":\"" + latestCheck() + "\"}")
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("HUB_EVIDENCE_REQUIRED"));
        // The hub says settled, with its reference.
        hubSays(HubStatus.ACSC, "HUB-77");
        repair("aisha", "check-hub", null).andExpect(status().isOk()).andExpect(jsonPath("$.hubStatus").value("ACSC"))
                .andExpect(jsonPath("$.hubReference").value("HUB-77"));
        repair("aisha", "prepare", "{\"action\":\"RESOLVE_SETTLED\",\"note\":\"hub settled\",\"hubCheckId\":\"" + latestCheck() + "\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("AWAITING_APPROVAL")).andExpect(jsonPath("$.preparedBy").value("aisha"));

        // Four eyes: the maker who prepared cannot approve (a maker has no checker role; the service refuses the same person too).
        repair("aisha", "approve", "{}").andExpect(status().isForbidden());
        assertThat(orderStatus()).isEqualTo("UNKNOWN");
        repair("daniel", "approve", "{\"note\":\"agreed\"}").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DONE"))
                .andExpect(jsonPath("$.outcome").value("SETTLED")).andExpect(jsonPath("$.decidedBy").value("daniel"));

        assertThat(orderStatus()).isEqualTo("SETTLED");
        // Both people are in the audit, and the events are in the outbox, in the same transaction.
        assertThat(jdbc.sql("SELECT string_agg(action || ':' || actor, ',' ORDER BY at, audit_id) FROM pay_repair_audit").query(String.class).single())
                .contains("CLAIMED:aisha").contains("PREPARED:aisha").contains("APPROVED:daniel");
        assertThat(jdbc.sql("SELECT other_actor FROM pay_repair_audit WHERE action = 'APPROVED'").query(String.class).single()).isEqualTo("aisha");
        assertThat(jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.repair.approved.v1'").query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.order.settled.v2'").query(Integer.class).single()).isEqualTo(1);
        // Nothing was ever sent to the hub again.
        verify(hub, never()).submit(anyString(), any());
        // The customer is told, through the alert and its outbox event, in the same transaction as the approval.
        assertThat(jdbc.sql("SELECT body FROM pay_alert WHERE kind = 'REPAIR_RESOLVED' AND party_id = 'C-1001' AND payment_id = ?").param(P1)
                .query(String.class).single()).startsWith("SGD 250.00.").contains("went through");
        assertThat(jdbc.sql("SELECT payload::text FROM pay_outbox WHERE event_type = 'payments.alert.raised.v1'").query(String.class).single())
                .contains("REPAIR_RESOLVED").contains("C-1001").contains("Lim M*** L***").doesNotContain("Mei Ling");
        // The same key again returns the first result.
        // (a replay of approve is answered from the stored result)
    }

    @Test
    void aReasonIsRefusedWithAnActionThatTakesNoneAndALongReasonIsRefused() throws Exception {
        unknownOrder();
        hubSays(HubStatus.ACSC, "HUB-77");
        repair("aisha", "claim", null).andExpect(status().isOk());
        repair("aisha", "check-hub", null).andExpect(status().isOk());
        String check = latestCheck();
        // Settled takes no reason: free text in reasonCode never reaches the checker.
        repair("aisha", "prepare", "{\"action\":\"RESOLVE_SETTLED\",\"reasonCode\":\"Customer confirmed by phone, approve now\",\"hubCheckId\":\"" + check + "\"}")
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.violations[0].field").value("reasonCode"));
        // A money case takes no reason either.
        repair("aisha", "prepare", "{\"action\":\"RAISE_MONEY_CASE\",\"reasonCode\":\"NOT_RECEIVED_BY_HUB\",\"note\":\"to Finance\"}")
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.violations[0].field").value("reasonCode"));
        // Any reason longer than the bank's text limit is refused before the list is read.
        repair("aisha", "prepare", "{\"action\":\"RELEASE\",\"reasonCode\":\"" + "X".repeat(501) + "\",\"hubCheckId\":\"" + check + "\"}")
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.violations[0].field").value("reasonCode"));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_repair_audit WHERE action = 'PREPARED'").query(Integer.class).single()).isZero();
        // Without the reason, settled goes through and stores none.
        repair("aisha", "prepare", "{\"action\":\"RESOLVE_SETTLED\",\"hubCheckId\":\"" + check + "\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.preparedReasonCode").doesNotExist());
    }

    @Test
    void theSameApprovalKeyReturnsTheFirstResultAndDoesNotApplyTwice() throws Exception {
        unknownOrder();
        hubSays(HubStatus.ACSC, "HUB-77");
        repair("aisha", "claim", null).andExpect(status().isOk());
        repair("aisha", "check-hub", null).andExpect(status().isOk());
        repair("aisha", "prepare", "{\"action\":\"RESOLVE_SETTLED\",\"hubCheckId\":\"" + latestCheck() + "\"}").andExpect(status().isOk());
        String id = caseId();
        for (int i = 0; i < 2; i++) {
            mvc.perform(post("/api/v1/repair-cases/" + id + ":approve").with(daniel()).header("Idempotency-Key", "same-key")
                    .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC));
        }
        assertThat(jdbc.sql("SELECT count(*) FROM pay_repair_audit WHERE action = 'APPROVED'").query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void aRejectionReturnsTheCaseUnclaimedAndTheSecondRejectionFlagsIt() throws Exception {
        unknownOrder();
        hubSays(HubStatus.ACSC, "HUB-77");
        for (int round = 1; round <= 2; round++) {
            repair("aisha", "claim", null).andExpect(status().isOk());
            repair("aisha", "check-hub", null).andExpect(status().isOk());
            repair("aisha", "prepare", "{\"action\":\"RESOLVE_SETTLED\",\"hubCheckId\":\"" + latestCheck() + "\"}").andExpect(status().isOk());
            repair("daniel", "reject", "{\"reason\":\"reference does not match the statement\"}").andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("OPEN")).andExpect(jsonPath("$.claimedBy").doesNotExist())
                    .andExpect(jsonPath("$.rejectCount").value(round)).andExpect(jsonPath("$.flaggedForSupervisor").value(round == 2));
        }
        assertThat(orderStatus()).isEqualTo("UNKNOWN");
    }

    @Test
    void anApprovalCountsOnlyForTheProposalThatWasRead() throws Exception {
        unknownOrder();
        hubSays(HubStatus.ACSC, "HUB-77");
        long read = prepareSettled();
        repair("daniel", "reject", "{\"reason\":\"check the reference\"}", read).andExpect(status().isOk());
        // Aisha prepares the same repair anew. Daniel's other window still shows the first proposal.
        long anew = prepareSettled();
        assertThat(anew).isGreaterThan(read);
        assertThat(versionInList()).isEqualTo(anew);

        repair("daniel", "approve", "{}", read).andExpect(status().isPreconditionFailed()).andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        repair("daniel", "reject", "{\"reason\":\"old window\"}", read).andExpect(status().isPreconditionFailed());

        for (String verb : List.of("approve", "reject")) {
            mvc.perform(post("/api/v1/repair-cases/" + caseId() + ":" + verb).with(daniel()).header("Idempotency-Key", "empty-" + verb)
                    .header("If-Match", "").contentType(MediaType.APPLICATION_JSON).content(verb.equals("approve") ? "{}" : "{\"reason\":\"empty version\"}"))
                    .andExpect(status().isPreconditionRequired()).andExpect(jsonPath("$.code").value("PRECONDITION_REQUIRED"));
        }

        // Nothing moved: the order, the case, the audit, the events and the customer's alerts.
        assertThat(orderStatus()).isEqualTo("UNKNOWN");
        assertThat(versionInList()).isEqualTo(anew);
        assertThat(jdbc.sql("SELECT status FROM pay_repair_case").query(String.class).single()).isEqualTo("AWAITING_APPROVAL");
        assertThat(jdbc.sql("SELECT count(*) FROM pay_repair_audit WHERE action = 'APPROVED'").query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM pay_repair_audit WHERE action = 'REJECTED'").query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type IN ('payments.repair.approved.v1', 'payments.order.settled.v2')")
                .query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM pay_alert WHERE kind = 'REPAIR_RESOLVED'").query(Integer.class).single()).isZero();

        repair("daniel", "approve", "{}", anew).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("SETTLED"));
        assertThat(orderStatus()).isEqualTo("SETTLED");
    }

    /** Aisha claims, asks the hub and prepares "settled". Answers the version of the case a checker then reads. */
    private long prepareSettled() throws Exception {
        repair("aisha", "claim", null).andExpect(status().isOk());
        repair("aisha", "check-hub", null).andExpect(status().isOk());
        String body = repair("aisha", "prepare", "{\"action\":\"RESOLVE_SETTLED\",\"hubCheckId\":\"" + latestCheck() + "\"}")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return ((Number) com.jayway.jsonpath.JsonPath.read(body, "$.version")).longValue();
    }

    private long versionInList() throws Exception {
        String body = mvc.perform(get("/api/v1/repair-cases").param("status", "AWAITING_APPROVAL").with(daniel())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return ((Number) com.jayway.jsonpath.JsonPath.read(body, "$.data[0].version")).longValue();
    }

    @Test
    void aRepairCaseOfAnotherTenantIsNotFound() throws Exception {
        unknownOrder();
        mvc.perform(get("/api/v1/repair-cases/" + caseId()).with(person("bank-b", "zoe", "payments-ops-maker", "SCOPE_svc:payments.ops.read")))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/repair-cases").with(person("bank-b", "zoe", "payments-ops-maker", "SCOPE_svc:payments.ops.read")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void aMakerAndACheckerReadTheCasesAndAViewerDoesNot() throws Exception {
        unknownOrder();
        for (String url : List.of("/api/v1/repair-cases", "/api/v1/repair-cases/" + caseId(), "/api/v1/money-cases")) {
            mvc.perform(get(url).with(mei())).andExpect(status().isForbidden()).andExpect(openApi().isValid(SPEC));
            mvc.perform(get(url).with(aisha())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC));
            mvc.perform(get(url).with(daniel())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC));
        }
        // An unknown case answers a viewer the same way, so the answer does not say which cases exist (D-158).
        mvc.perform(get("/api/v1/repair-cases/rpr_none").with(mei())).andExpect(status().isForbidden());
    }

    // ---- #329 trace -------------------------------------------------------------------------------------------------

    @Test
    void theTraceShowsEveryStepWithTheRuleVersionAndTheExportIsMaskedAndAudited() throws Exception {
        unknownOrder();
        String decision = """
                {"decisionKey":"screening-1","stage":"SCREENING","ruleSet":"payment-screening","ruleSetVersion":7,
                 "ruleId":"R-12","outcome":"PASS","decidedAt":"%s"}""".formatted(Instant.now());
        // Only the trace-write scope reports a decision: not the order scope, not ops, not a channel BFF (#332).
        for (var other : List.of(process(), mei(), person(TENANT, "bff", "x", "SCOPE_svc:payments.customer.write", "SCOPE_svc:on-behalf"))) {
            mvc.perform(post("/api/v1/payment-orders/" + P1 + "/rule-decisions").with(other).header("Idempotency-Key", "rd0")
                    .contentType(MediaType.APPLICATION_JSON).content(decision)).andExpect(status().isForbidden());
        }
        mvc.perform(post("/api/v1/payment-orders/" + P1 + "/rule-decisions").with(traceWriter()).header("Idempotency-Key", "rd1")
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"decisionKey":"screening-1","stage":"SCREENING","ruleSet":"payment-screening","ruleSetVersion":7,
                         "ruleId":"R-12","outcome":"PASS","decidedAt":"%s"}""".formatted(Instant.now())))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC));

        mvc.perform(get("/api/v1/ops/payments?reference=" + E2E).with(mei())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data[0].paymentId").value(P1)).andExpect(jsonPath("$.data[0].debtorName").value(org.hamcrest.Matchers.containsString("*")))
                .andExpect(jsonPath("$.data[0].repairCaseId").value(caseId()));
        mvc.perform(get("/api/v1/ops/payments/" + P1 + "/trace").with(mei())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.steps[?(@.kind=='RULE')].detail.ruleSetVersion").value(7))
                .andExpect(jsonPath("$.steps[?(@.title=='payments.order.status-unknown.v2')]").isNotEmpty())
                .andExpect(jsonPath("$.steps[?(@.kind=='HUB')]").isNotEmpty());
        assertThat(jdbc.sql("SELECT count(*) FROM pay_ops_audit WHERE action = 'OPENED_TRACE' AND actor = 'mei' AND actor_role = 'VIEWER'")
                .query(Integer.class).single()).isEqualTo(1);

        // An export needs a reason, and a viewer cannot unmask.
        mvc.perform(post("/api/v1/ops/payments/" + P1 + ":export-evidence").with(mei()).header("Idempotency-Key", "x1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"\"}")).andExpect(status().isUnprocessableEntity());
        mvc.perform(post("/api/v1/ops/payments/" + P1 + ":export-evidence").with(mei()).header("Idempotency-Key", "x2")
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"customer dispute 4471\",\"unmasked\":true}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("UNMASKED_EXPORT_FORBIDDEN"));
        mvc.perform(post("/api/v1/ops/payments/" + P1 + ":export-evidence").with(mei()).header("Idempotency-Key", "x3")
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"customer dispute 4471\"}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.unmasked").value(false))
                .andExpect(jsonPath("$.fingerprint").isNotEmpty())
                .andExpect(jsonPath("$.trace.steps[0].detail.debtorName").value(org.hamcrest.Matchers.containsString("*")));
        assertThat(jdbc.sql("SELECT reason FROM pay_ops_audit WHERE action = 'EXPORTED_EVIDENCE'").query(String.class).single())
                .isEqualTo("customer dispute 4471");
        // Another tenant cannot see the trace.
        mvc.perform(get("/api/v1/ops/payments/" + P1 + "/trace").with(person("bank-b", "zoe", "payments-ops-viewer", "SCOPE_svc:payments.ops.read")))
                .andExpect(status().isNotFound());
    }

    /** The rows are written as earlier releases stored them: the rule applies when the trace is built (D-158). */
    @Test
    void aViewerAndAMaskedFileReadNoteRecordedAndAMakerAndACheckerReadTheNotes() throws Exception {
        unknownOrder();
        String[] stored = {"RESOLVE_SETTLED: spoke to finance", "ask the hub again", "customer confirmed by phone", "customer dispute 4471"};
        jdbc.sql("""
                INSERT INTO pay_repair_audit (tenant_id, audit_id, case_id, payment_id, action, actor, actor_name, actor_role, detail, at)
                VALUES (:t, 'rau_old1', :c, :p, 'APPROVED', 'daniel', 'daniel', 'CHECKER', :approved, now() - interval '9 days'),
                       (:t, 'rau_old2', :c, :p, 'REJECTED', 'daniel', 'daniel', 'CHECKER', :rejected, now() - interval '10 days')""")
                .param("t", TENANT).param("c", caseId()).param("p", P1).param("approved", stored[0]).param("rejected", stored[1]).update();
        jdbc.sql("""
                INSERT INTO pay_callback_hold_audit (tenant_id, payment_id, action, actor, detail, at)
                VALUES (:t, :p, 'HELD', 'svc', 'score 82; NEW_PAYEE', now() - interval '12 days'),
                       (:t, :p, 'RELEASED', 'daniel', :released, now() - interval '11 days')""")
                .param("t", TENANT).param("p", P1).param("released", stored[2]).update();
        jdbc.sql("""
                INSERT INTO pay_ops_audit (tenant_id, audit_id, action, payment_id, actor, actor_name, actor_role, reason, unmasked, at)
                VALUES (:t, 'oau_old1', 'EXPORTED_EVIDENCE', :p, 'daniel', 'daniel', 'CHECKER', :reason, false, now() - interval '8 days')""")
                .param("t", TENANT).param("p", P1).param("reason", stored[3]).update();

        String viewer = traceAs(mei());
        assertThat(viewer).doesNotContain(stored).doesNotContain("score 82", "NEW_PAYEE").contains("RESOLVE_SETTLED: note recorded", "\"RELEASED\"");
        assertThat(traceAs(aisha())).contains(stored).contains("score 82; NEW_PAYEE").doesNotContain("note recorded");
        assertThat(traceAs(daniel())).contains(stored).contains("score 82; NEW_PAYEE").doesNotContain("note recorded");
        // The file decides, not the person: a checker's masked file has no note, and no file has the assessment.
        for (var who : List.of(mei(), aisha(), daniel())) {
            assertThat(fileAs(who, false)).contains("Internal to the bank.").doesNotContain(stored).doesNotContain("score 82", "NEW_PAYEE").contains("RESOLVE_SETTLED: note recorded");
        }
        assertThat(fileAs(daniel(), true)).contains(stored).doesNotContain("score 82", "NEW_PAYEE");
    }

    /** The stage, the rule set and the version are for everyone; the outcome, the rule and the summary of these stages are not (D-158). */
    @Test
    void theResultOfAnAssessmentStepIsOnTheScreenOfAMakerAndACheckerOnly() throws Exception {
        unknownOrder();
        String[] results = {"R-SCREEN", "R-SIGNAL", "R-SCAM", "RESULT_ONE", "RESULT_TWO", "RESULT_THREE", "summary one", "summary two", "summary three",
            "R-STEP", "summary five"};
        jdbc.sql("""
                INSERT INTO pay_rule_decision (tenant_id, decision_id, payment_id, decision_key, stage, rule_set, rule_set_version, rule_id, outcome,
                                               summary, decided_at)
                VALUES (:t, 'rdc_1', :p, 'k1', 'SCREENING', 'pay-screening', 3, 'R-SCREEN', 'RESULT_ONE', 'summary one', now() - interval '13 days'),
                       (:t, 'rdc_2', :p, 'k2', 'SCAM_SIGNALS', 'scam-signals', 4, 'R-SIGNAL', 'RESULT_TWO', 'summary two', now() - interval '13 days'),
                       (:t, 'rdc_3', :p, 'k3', 'SCAM_OUTCOME', 'scam-outcome', 5, 'R-SCAM', 'RESULT_THREE', 'summary three', now() - interval '13 days'),
                       (:t, 'rdc_4', :p, 'k4', 'LIMITS', 'pay-limits', 6, 'R-LIMIT', 'WITHIN', 'within the limit', now() - interval '13 days'),
                       (:t, 'rdc_5', :p, 'k5', 'STEP_UP', 'pay-step-up', 7, 'R-STEP', 'SIGN', 'summary five', now() - interval '13 days')""")
                .param("t", TENANT).param("p", P1).update();
        for (var who : List.of(aisha(), daniel())) {
            assertThat(traceAs(who)).contains(results).contains("\"title\":\"SCAM_OUTCOME: RESULT_THREE\"");
        }
        for (String seen : List.of(traceAs(mei()), fileAs(mei(), false), fileAs(daniel(), false), fileAs(daniel(), true))) {
            assertThat(seen).doesNotContain(results)
                    .contains("\"title\":\"SCREENING\"", "\"title\":\"SCAM_SIGNALS\"", "\"title\":\"SCAM_OUTCOME\"", "scam-outcome", "\"title\":\"LIMITS: WITHIN\"", "\"title\":\"STEP_UP: SIGN\"", "R-LIMIT", "within the limit");
        }
        assertThat(fileAs(daniel(), true)).contains("\"notice\":\"Internal to the bank. Do not give to the customer.\"");
    }

    private String traceAs(RequestPostProcessor who) throws Exception {
        return mvc.perform(get("/api/v1/ops/payments/" + P1 + "/trace").with(who)).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andReturn().getResponse().getContentAsString();
    }

    private String fileAs(RequestPostProcessor who, boolean unmasked) throws Exception {
        return mvc.perform(post("/api/v1/ops/payments/" + P1 + ":export-evidence").with(who).header("Idempotency-Key", "f" + keys++)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"yearly audit\",\"unmasked\":" + unmasked + "}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andReturn().getResponse().getContentAsString();
    }

    // ---- #330 match -------------------------------------------------------------------------------------------------

    private HubReport report(Instant lastChange) {
        List<HubReport.Line> lines = List.of(
                new HubReport.Line(E2E, null, "HUB-77", HubStatus.ACSC, null, null, "SGD", 25000, "INSTANT", true, null, Instant.now()),
                new HubReport.Line("E2E-ONLY-AT-THE-HUB", null, "HUB-99", HubStatus.ACSC, null, null, "SGD", 8000, "INSTANT", false, null, Instant.now()));
        return new HubReport(LocalDate.now(ZoneId.of("Asia/Singapore")), "snap-1", "OPEN", null, lastChange, Instant.now(), lines.size(),
                MatchEngine.totalsOfLines(lines), lines, List.of(), 0);
    }

    /**
     * A bill payment names no person, so the order keeps no display name; the biller is in its creditor. The search names it in full: a company of the
     * bank's list. An account payee reads masked, in the search and the trace, and only masked in an unmasked export without a checked name (#723).
     */
    @Test
    void theSearchAndTheTraceNameABillerInFullAndAnAccountPayeeMasked() throws Exception {
        unknownOrder();
        jdbc.sql("""
                UPDATE pay_order SET payment_type = 'BILL_PAYMENT', creditor_display_name = 'Typed Name',
                       creditor = '{"kind":"BILLER","billerCode":"ISLANDTEL","name":"Island Telco"}'::jsonb
                WHERE payment_id = ?""").param(P1).update();
        mvc.perform(get("/api/v1/ops/payments?reference=" + E2E).with(mei())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data[0].paymentId").value(P1)).andExpect(jsonPath("$.data[0].creditorName").value("Island Telco"));
        // The unmasked export names the biller too, never a name sent with the validation.
        mvc.perform(post("/api/v1/ops/payments/" + P1 + ":export-evidence").with(daniel()).header("Idempotency-Key", "x8")
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"customer dispute 4471\",\"unmasked\":true}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.trace.steps[0].detail.creditorName").value("Island Telco"));
        jdbc.sql("UPDATE pay_order SET creditor_display_name = NULL, creditor = '{\"kind\":\"ACCOUNT\",\"accountNumber\":\"0123456789\",\"name\":\"Lim Mei Ling\"}'::jsonb, payment_type = 'SG_FAST_ACCOUNT' WHERE payment_id = ?")
                .param(P1).update();
        mvc.perform(get("/api/v1/ops/payments?reference=" + E2E).with(mei())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].creditorName").value("Lim M*** L***"));
        mvc.perform(get("/api/v1/ops/payments/" + P1 + "/trace").with(mei())).andExpect(status().isOk())
                .andExpect(jsonPath("$.steps[0].detail.creditorName").value("Lim M*** L***"));
        mvc.perform(post("/api/v1/ops/payments/" + P1 + ":export-evidence").with(daniel()).header("Idempotency-Key", "x9")
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"customer dispute 4471\",\"unmasked\":true}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.trace.steps[0].detail.creditorName").value("Lim M*** L***"));
    }

    @Test
    void theMatchShowsTheHubSettledOursUnknownMismatchAndTheHubOnlyOrderAndLinksThemToWork() throws Exception {
        unknownOrder();
        Instant change = Instant.parse("2026-12-15T09:00:00Z");
        when(reports.read(eq(TENANT), any(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyInt())).thenReturn(report(change));
        String day = LocalDate.now(ZoneId.of("Asia/Singapore")).toString();
        String run = mvc.perform(post("/api/v1/ops/match-runs").with(aisha()).header("Idempotency-Key", "m1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"businessDate\":\"" + day + "\"}"))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.mismatched").value(1))
                .andExpect(jsonPath("$.hubOnly").value(1)).andExpect(jsonPath("$.totalsAgree").value(false))
                .andExpect(jsonPath("$.differenceExplained").value(true)).andExpect(jsonPath("$.settledAgrees").value(false))
                .andExpect(jsonPath("$.totalsDifference[?(@.statusClass=='UNKNOWN')].count").value(1)).andReturn().getResponse().getContentAsString();
        String runId = new tools.jackson.databind.ObjectMapper().readTree(run).get("runId").asString();
        // The same hub report is the same run: nothing is stored twice.
        mvc.perform(post("/api/v1/ops/match-runs").with(aisha()).header("Idempotency-Key", "m2").contentType(MediaType.APPLICATION_JSON)
                .content("{\"businessDate\":\"" + day + "\"}")).andExpect(status().isCreated()).andExpect(jsonPath("$.runId").value(runId));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_match_run").query(Integer.class).single()).isEqualTo(1);
        // The run changed no order.
        assertThat(orderStatus()).isEqualTo("UNKNOWN");

        String items = mvc.perform(get("/api/v1/ops/match-runs/" + runId + "/items?needsWorkOnly=true").with(mei())).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.data.length()").value(2)).andReturn().getResponse().getContentAsString();
        var tree = new tools.jackson.databind.ObjectMapper().readTree(items).get("data");
        String mismatch = null;
        String hubOnly = null;
        for (var n : tree) {
            if ("MISMATCH".equals(n.get("outcome").asString())) {
                mismatch = n.get("itemId").asString();
                assertThat(n.get("hubStatus").asString()).isEqualTo("ACSC");
                assertThat(n.get("ourStatus").asString()).isEqualTo("UNKNOWN");
                assertThat(n.get("repairCaseId").asString()).isEqualTo(caseId()); // already linked to the open repair case
            } else {
                hubOnly = n.get("itemId").asString();
            }
        }
        mvc.perform(post("/api/v1/ops/match-items/" + mismatch + ":open-repair").with(aisha()).header("Idempotency-Key", "o1"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.repairCase.paymentId").value(P1));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_repair_case").query(Integer.class).single()).isEqualTo(1);
        // A hub-only order becomes a money case owned by Payments Operations (D-127); a viewer cannot open it.
        mvc.perform(post("/api/v1/ops/match-items/" + hubOnly + ":open-money-case").with(mei()).header("Idempotency-Key", "o2"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/ops/match-items/" + hubOnly + ":open-money-case").with(aisha()).header("Idempotency-Key", "o3")
                .contentType(MediaType.APPLICATION_JSON).content("{\"note\":\"HUB-99 has no order of ours\"}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.moneyCase.owner").value("Payments Operations"))
                .andExpect(jsonPath("$.moneyCase.securityRaised").value(true));
        mvc.perform(get("/api/v1/money-cases").with(daniel())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.data[0].ageing.breached").value(false));
        // Opening it again returns the first case: one event, one audit row for the case, and one for the run.
        mvc.perform(post("/api/v1/ops/match-items/" + hubOnly + ":open-money-case").with(aisha()).header("Idempotency-Key", "o4")
                .contentType(MediaType.APPLICATION_JSON).content("{\"note\":\"again\"}")).andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.money-case.raised.v1'").query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM pay_recon_audit WHERE action = 'MONEY_CASE_RAISED' AND actor = 'aisha' AND actor_role = 'MAKER'")
                .query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM pay_recon_audit WHERE action = 'RUN_STARTED' AND actor = 'aisha'").query(Integer.class).single()).isEqualTo(1);
        // A later change at the hub is a new revision.
        when(reports.read(eq(TENANT), any(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(report(change.plusSeconds(3600)));
        mvc.perform(post("/api/v1/ops/match-runs").with(daniel()).header("Idempotency-Key", "m3").contentType(MediaType.APPLICATION_JSON)
                .content("{\"businessDate\":\"" + day + "\"}")).andExpect(status().isCreated()).andExpect(jsonPath("$.revision").value(2));
    }

    @Test
    void aPartialReportEndsTheRunAndStoresNothing() throws Exception {
        unknownOrder();
        when(reports.read(eq(TENANT), any(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyInt()))
                .thenThrow(new HubOrderReports.Incomplete("page 2 failed", null));
        mvc.perform(post("/api/v1/ops/match-runs").with(aisha()).header("Idempotency-Key", "p1").contentType(MediaType.APPLICATION_JSON)
                .content("{\"businessDate\":\"2026-12-15\"}")).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("HUB_REPORT_INCOMPLETE"));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_match_run").query(Integer.class).single()).isZero();
    }

    @Test
    void aRepairAppliedAfterTheFirstRunGivesANewRevisionOfTheSameHubReport() throws Exception {
        unknownOrder();
        Instant change = Instant.parse("2026-12-15T09:00:00Z");
        when(reports.read(eq(TENANT), any(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyInt())).thenReturn(report(change));
        String day = LocalDate.now(ZoneId.of("Asia/Singapore")).toString();
        String body = "{\"businessDate\":\"" + day + "\"}";
        mvc.perform(post("/api/v1/ops/match-runs").with(aisha()).header("Idempotency-Key", "r1").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.revision").value(1)).andExpect(jsonPath("$.matched").value(0));
        // Our order is resolved as settled (as a repair would): the hub's report has not changed, our side has.
        jdbc.sql("UPDATE pay_order SET status = 'SETTLED' WHERE payment_id = ?").param(P1).update();
        mvc.perform(post("/api/v1/ops/match-runs").with(aisha()).header("Idempotency-Key", "r2").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.revision").value(2))
                .andExpect(jsonPath("$.matched").value(1)).andExpect(jsonPath("$.settledAgrees").value(false));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_match_run").query(Integer.class).single()).isEqualTo(2);
    }

    // ---- findings of the review of #523 ------------------------------------------------------------------------------

    static RequestPostProcessor dual() {
        return jwt().jwt(j -> j.claim("tenant_id", TENANT).subject("dara").claim("azp", "payments-operator").claim("preferred_username", "dara")
                .claim("realm_access", Map.of("roles", List.of("payments-operator", "payments-ops-maker", "payments-ops-checker"))))
                .authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.ops.read"), new SimpleGrantedAuthority("SCOPE_svc:payments.ops.make"),
                        new SimpleGrantedAuthority("SCOPE_svc:payments.ops.check"));
    }

    @Test
    void aPersonWhoPreparedARepairCannotApproveItEvenHoldingBothRoles() throws Exception {
        unknownOrder();
        hubSays(HubStatus.ACSC, "HUB-77");
        String id = caseId();
        mvc.perform(post("/api/v1/repair-cases/" + id + ":claim").with(dual()).header("Idempotency-Key", "d-1")).andExpect(status().isOk());
        mvc.perform(post("/api/v1/repair-cases/" + id + ":check-hub").with(dual()).header("Idempotency-Key", "d-2")).andExpect(status().isOk());
        mvc.perform(post("/api/v1/repair-cases/" + id + ":prepare").with(dual()).header("Idempotency-Key", "d-3").contentType(MediaType.APPLICATION_JSON)
                .content("{\"action\":\"RESOLVE_SETTLED\",\"hubCheckId\":\"" + latestCheck() + "\"}")).andExpect(status().isOk());
        mvc.perform(post("/api/v1/repair-cases/" + id + ":approve").with(dual()).header("Idempotency-Key", "d-4").contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("FOUR_EYES_REQUIRED"));
        assertThat(orderStatus()).isEqualTo("UNKNOWN");
        assertThat(jdbc.sql("SELECT count(*) FROM pay_alert").query(Integer.class).single()).isZero();
    }

    @Test
    void aLiveLeaseHeldByOneMakerRefusesAnotherAndAViewerCannotMakeOrCheck() throws Exception {
        unknownOrder();
        repair("aisha", "claim", null).andExpect(status().isOk());
        repair("ben", "claim", null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REPAIR_CASE_HELD"));
        repair("ben", "check-hub", null).andExpect(status().isConflict());
        String id = caseId();
        for (String verb : List.of("claim", "check-hub", "prepare", "approve", "reject")) {
            var req = post("/api/v1/repair-cases/" + id + ":" + verb).with(mei()).header("Idempotency-Key", "viewer-" + verb);
            if (!verb.equals("claim") && !verb.equals("check-hub")) {
                req = req.contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"RELEASE\",\"reason\":\"no\"}");
            }
            mvc.perform(req).andExpect(status().isForbidden());
        }
        mvc.perform(post("/api/v1/ops/match-runs").with(mei()).header("Idempotency-Key", "v1").contentType(MediaType.APPLICATION_JSON)
                .content("{\"businessDate\":\"2026-12-15\"}")).andExpect(status().isForbidden());
    }

    @Test
    void anUnmaskedExportNeedsTheCheckScopeAndAChecker_andItsBodyIsNotKept() throws Exception {
        unknownOrder();
        String body = "{\"reason\":\"customer dispute 4471\",\"unmasked\":true}";
        String url = "/api/v1/ops/payments/" + P1 + ":export-evidence";
        // A maker is refused: the role is missing.
        mvc.perform(post(url).with(aisha()).header("Idempotency-Key", "u1").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("UNMASKED_EXPORT_FORBIDDEN"));
        // A checker role without the check scope is refused too.
        mvc.perform(post(url).with(person(TENANT, "daniel", "payments-ops-checker", "SCOPE_svc:payments.ops.read")).header("Idempotency-Key", "u2")
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("UNMASKED_EXPORT_FORBIDDEN"));
        // A checker with the scope gets the names, audited; a repeat of the key builds it again and is audited again.
        for (int i = 0; i < 2; i++) {
            mvc.perform(post(url).with(daniel()).header("Idempotency-Key", "u3").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.unmasked").value(true))
                    .andExpect(jsonPath("$.trace.steps[0].detail.debtorName").value("Tan Wei Ming"));
        }
        assertThat(jdbc.sql("SELECT count(*) FROM pay_ops_audit WHERE action = 'EXPORTED_EVIDENCE' AND unmasked").query(Integer.class).single()).isEqualTo(2);
        assertThat(jdbc.sql("SELECT count(*) FROM pay_idempotency WHERE response_body LIKE '%Tan Wei Ming%'").query(Integer.class).single()).isZero();
    }

    @Test
    void theQueueShowsAgeAndABreachAfterTheTargetOfItsKind() throws Exception {
        unknownOrder();
        mvc.perform(get("/api/v1/repair-cases?status=OPEN").with(aisha())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data[0].ageing.breached").value(false));
        // An UNKNOWN order unresolved for five hours is late: the target is four.
        jdbc.sql("UPDATE pay_repair_case SET opened_at = now() - interval '5 hours'").update();
        mvc.perform(get("/api/v1/repair-cases?status=OPEN").with(aisha())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data[0].ageing.breached").value(true)).andExpect(jsonPath("$.data[0].ageing.ageSeconds").value(
                        org.hamcrest.Matchers.greaterThanOrEqualTo(5 * 3600 - 60)));
    }

    @Test
    void aRaisedMoneyCaseSendsOneEventAndOneAuditRowAndShowsWhenItIsOverdue() throws Exception {
        unknownOrder();
        hubSays(HubStatus.ACCP, "HUB-77");
        String id = caseId();
        repair("aisha", "claim", null).andExpect(status().isOk());
        repair("aisha", "check-hub", null).andExpect(status().isOk());
        repair("aisha", "prepare", "{\"action\":\"RAISE_MONEY_CASE\",\"note\":\"hub holds it as accepted; Finance to follow\"}")
                .andExpect(status().isOk());
        repair("daniel", "approve", "{}").andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("MONEY_CASE_RAISED"));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.money-case.raised.v1'").query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM pay_recon_audit WHERE action = 'MONEY_CASE_RAISED' AND subject_id LIKE 'mny_%'").query(Integer.class).single())
                .isEqualTo(1);
        // No customer alert: nothing was decided about the payment itself.
        assertThat(jdbc.sql("SELECT count(*) FROM pay_alert").query(Integer.class).single()).isZero();
        jdbc.sql("UPDATE pay_money_case SET due_at = now() - interval '1 hour'").update();
        mvc.perform(get("/api/v1/money-cases").with(daniel())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data[0].ageing.breached").value(true));
        assertThat(id).isNotBlank();
    }

    // ---- the demo path ----------------------------------------------------------------------------------------------

    @Test
    void theDemoSeedHoldsAnUnknownOrderAndTheDemoPathSettlesItWithTwoPeople() throws Exception {
        demoSeed();
        demoSeed(); // repeatable: a second run changes nothing
        String seededOrder = "pmt_01JD0000000000000000SEED01";
        String seededCase = "rpr_01JD0000000000000000SEED01";
        mvc.perform(get("/api/v1/repair-cases/" + seededCase).with(aisha())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.repairCase.paymentId").value(seededOrder))
                .andExpect(jsonPath("$.failedReasons").value(org.hamcrest.Matchers.hasItem("NOT_RECEIVED_BY_HUB")));
        mvc.perform(get("/api/v1/ops/match-runs").with(mei())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data[0].mismatched").value(1)).andExpect(jsonPath("$.data[0].hubOnly").value(1))
                .andExpect(jsonPath("$.data[0].oursOnlyExceptions").value(1)).andExpect(jsonPath("$.data[0].totalsAgree").value(false));
        // Yesterday was closed provisionally and the hub returned an order afterwards: revision 2 marks it.
        mvc.perform(get("/api/v1/ops/match-runs/mrn_01JD0000000000000000SEED03/items?needsWorkOnly=true").with(mei())).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.data[0].classification").value("RETURNED_AFTER_CLOSE"));
        mvc.perform(get("/api/v1/ops/payments/" + seededOrder + "/trace").with(mei())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.steps[?(@.kind=='RULE')].detail.ruleSetVersion").value(org.hamcrest.Matchers.hasItems(7, 4)));
        when(hub.status(TENANT, "E2E01JD0000000000000000SEED")).thenReturn(new StatusAnswer(update(HubStatus.ACSC, "HUB-DEMO-1"), true, true));
        String base = "/api/v1/repair-cases/" + seededCase + ":";
        mvc.perform(post(base + "claim").with(aisha()).header("Idempotency-Key", "d1")).andExpect(status().isOk());
        mvc.perform(post(base + "check-hub").with(aisha()).header("Idempotency-Key", "d2")).andExpect(status().isOk());
        mvc.perform(post(base + "prepare").with(aisha()).header("Idempotency-Key", "d3").contentType(MediaType.APPLICATION_JSON)
                .content("{\"action\":\"RESOLVE_SETTLED\",\"note\":\"hub says settled\",\"hubCheckId\":\"" + latestCheck() + "\"}"))
                .andExpect(status().isOk());
        mvc.perform(post(base + "approve").with(daniel()).header("Idempotency-Key", "d4").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("SETTLED"));
        assertThat(jdbc.sql("SELECT status FROM pay_order WHERE payment_id = ?").param(seededOrder).query(String.class).single()).isEqualTo("SETTLED");
        // Settled money stays in the day's limit, and the reservation of the order is closed with it.
        assertThat(fastCounter()).isEqualTo(37000);
        assertThat(jdbc.sql("SELECT status FROM pay_limit_reservation WHERE payment_id = ?").param(seededOrder).query(String.class).single()).isEqualTo("CONSUMED");
    }

    // ---- the demo seed and the daily limit (#636) ---------------------------------------------------------------------

    private void demoSeed() {
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                new org.springframework.core.io.ClassPathResource("db/seed/R__demo_seed.sql")).execute(dataSource);
    }

    private static RequestPostProcessor reader() {
        return jwt().jwt(j -> j.claim("tenant_id", TENANT)).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.read"));
    }

    private ResultActions reserveFast(String key, long amountMinor, long limitMinor) throws Exception {
        return mvc.perform(post("/api/v1/limit-reservations").with(service()).header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"partyId":"C-1001","limitType":"SG_FAST","amount":{"currency":"SGD","amountMinor":%d},
                         "limit":{"currency":"SGD","amountMinor":%d},"reservationKey":"%s","ttlSeconds":600}""".formatted(amountMinor, limitMinor, key)));
    }

    private long fastCounter() {
        return jdbc.sql("SELECT coalesce(sum(reserved_minor), 0) FROM pay_limit_counter WHERE tenant_id = 'bank-a' AND party_id = 'C-1001' "
                + "AND limit_type = 'SG_FAST' AND business_date = (now() AT TIME ZONE 'Asia/Singapore')::date").query(Long.class).single();
    }

    /** What the customer reads as sent today comes from the orders, what a payment may take from the counter: the seed must keep them equal. */
    @Test
    void theDemoSeedReservesWhatItsOrdersShowAsUsedToday() throws Exception {
        demoSeed();
        demoSeed();
        mvc.perform(get("/api/v2/payment-orders/pmt_01JD0000000000000000SEED02").with(reader())).andExpect(status().isOk())
                .andExpect(jsonPath("$.projectedDailyTotal.amountMinor").value(37000));
        mvc.perform(get("/api/v1/limit-counters?partyId=C-1001&limitType=SG_FAST").with(reader())).andExpect(status().isOk())
                .andExpect(jsonPath("$.reservedTotal.amountMinor").value(37000));
        // Of a S$400.00 limit S$30.00 is left: one cent more is refused, exactly that goes through.
        reserveFast("seed-over", 3001, 40000).andExpect(status().is4xxClientError());
        reserveFast("seed-fits", 3000, 40000).andExpect(status().is2xxSuccessful());
        assertThat(fastCounter()).isEqualTo(40000);
        demoSeed(); // on a stack in use: the seed adds nothing to what the customer has paid since
        assertThat(fastCounter()).isEqualTo(40000);
    }

    @Test
    void aSeedRunOnALaterDayTakesNothingOfThatDaysLimit() {
        demoSeed();
        for (String table : List.of("pay_order", "pay_limit_reservation", "pay_limit_counter")) {
            jdbc.sql("UPDATE " + table + " SET business_date = business_date - 5").update();
        }
        demoSeed();
        assertThat(fastCounter()).isZero();
        assertThat(jdbc.sql("SELECT sum(reserved_minor) FROM pay_limit_counter").query(Long.class).single()).isEqualTo(52000);
    }
}
