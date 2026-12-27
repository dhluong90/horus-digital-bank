package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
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
 * Bank caps per payment type, changed by maker-checker (#299). Linh (op-maker) proposes lowering the PayNow daily cap;
 * Bao (op-checker) approves; Satish's next PayNow payment above the new cap is refused with the limit and what is left.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false"})
@AutoConfigureMockMvc
class BankLimitCapsApiTest {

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
    static final String SATISH = "C-2001";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;

    @BeforeEach
    void clean() {
        jdbc.sql("ALTER TABLE pay_control_audit DISABLE TRIGGER pay_control_audit_no_truncate").update();
        jdbc.sql("TRUNCATE pay_bank_limit_change, pay_bank_limit_cap, pay_control_audit, pay_limit_counter, "
                + "pay_limit_reservation, pay_idempotency, pay_outbox, pay_customer_limit").update();
        jdbc.sql("DELETE FROM pay_order").update();
        jdbc.sql("ALTER TABLE pay_control_audit ENABLE TRIGGER pay_control_audit_no_truncate").update();
    }

    static RequestPostProcessor operator(String tenant, String subject) {
        return OperatorTokens.operator(tenant, subject);
    }

    static final RequestPostProcessor MAKER = operator("bank-a", "op-maker");
    static final RequestPostProcessor CHECKER = OperatorTokens.checker("bank-a", "op-checker");

    private static String proposal(long dailyMinor, long perPaymentMinor) {
        return """
                {"limitType":"SG_P2P","dailyLimit":{"currency":"SGD","amountMinor":%d},
                 "perPaymentLimit":{"currency":"SGD","amountMinor":%d},"reason":"Scam wave on PayNow"}"""
                .formatted(dailyMinor, perPaymentMinor);
    }

    private String propose(String key, long dailyMinor, long perPaymentMinor) throws Exception {
        String body = mvc.perform(post("/api/v1/bank-limit-changes").with(MAKER).header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(proposal(dailyMinor, perPaymentMinor)))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(header().string("ETag", "\"1\""))
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
                .andReturn().getResponse().getContentAsString();
        return com.jayway.jsonpath.JsonPath.read(body, "$.changeId");
    }

    private ResultActions approve(String changeId, RequestPostProcessor who, String key, String ifMatch) throws Exception {
        return mvc.perform(post("/api/v1/bank-limit-changes/" + changeId + ":approve").with(who)
                .header("Idempotency-Key", key).header("If-Match", ifMatch)).andExpect(openApi().isValid(SPEC));
    }

    /** Satish reserves for a PayNow payment; the rule set allows SGD 5,000.00 a day. */
    private ResultActions payNow(String key, long amountMinor) throws Exception {
        return mvc.perform(post("/api/v1/limit-reservations").with(MAKER).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"partyId":"%s","limitType":"SG_P2P","paymentId":"pmt_%s","reservationKey":"rk-%s",
                         "amount":{"currency":"SGD","amountMinor":%d},"limit":{"currency":"SGD","amountMinor":500000},
                         "ttlSeconds":900}""".formatted(SATISH, key, key, amountMinor)));
    }

    private int auditRows(String action) {
        return jdbc.sql("SELECT count(*) FROM pay_control_audit WHERE action = ?").param(action).query(Integer.class).single();
    }

    private int events(String type) {
        return jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type = ?").param(type).query(Integer.class).single();
    }

    private ResultActions reject(String changeId, RequestPostProcessor who, String key) throws Exception {
        return mvc.perform(post("/api/v1/bank-limit-changes/" + changeId + ":reject").with(who).header("Idempotency-Key", key)
                .header("If-Match", "\"1\"").contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Not needed\"}"))
                .andExpect(openApi().isValid(SPEC));
    }

    private void nothingWasDecided(String changeId) throws Exception {
        mvc.perform(get("/api/v1/bank-limit-caps").with(CHECKER)).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data.length()").value(0));
        mvc.perform(get("/api/v1/bank-limit-changes/" + changeId).with(CHECKER)).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));
        assertThat(auditRows("BANK_LIMIT_APPROVED") + auditRows("BANK_LIMIT_REJECTED")).isZero();
    }

    @Test
    void aCheckerWhoAskedForAChangeCannotDecideItAndAnotherCheckerCan() throws Exception {
        String body = mvc.perform(post("/api/v1/bank-limit-changes").with(CHECKER).header("Idempotency-Key", "p1")
                        .contentType(MediaType.APPLICATION_JSON).content(proposal(50_000, 50_000)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String id = com.jayway.jsonpath.JsonPath.read(body, "$.changeId");

        approve(id, CHECKER, "a1", "\"1\"").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("FOUR_EYES_REQUIRED"));
        reject(id, CHECKER, "r1").andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("FOUR_EYES_REQUIRED"));
        nothingWasDecided(id);

        approve(id, OperatorTokens.checker("bank-a", "op-checker-2"), "a2", "\"1\"").andExpect(status().isOk())
                .andExpect(jsonPath("$.decidedBy").value("op-checker-2"));
    }

    /** D-150: another maker is a second person and still not a checker. A service token holds the write scope and is no person. */
    @Test
    void onlyACheckerDecidesAChange() throws Exception {
        String id = propose("p1", 50_000, 50_000);
        List<RequestPostProcessor> refused = List.of(MAKER, OperatorTokens.maker("bank-a", "op-maker-2"),
                OperatorTokens.viewer("bank-a", "op-viewer"), OperatorTokens.noRole("bank-a", "op-nobody"), OperatorTokens.service("bank-a"),
                OperatorTokens.customer("bank-a", SATISH), OperatorTokens.exchanged("bank-a", SATISH));
        int n = 0;
        for (RequestPostProcessor who : refused) {
            approve(id, who, "a-" + n, "\"1\"").andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
            reject(id, who, "r-" + n++).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        nothingWasDecided(id);

        approve(id, CHECKER, "a-ok", "\"1\"").andExpect(status().isOk());
    }

    @Test
    void anApprovedCapRefusesTheNextPaymentOverItWithAPlainMessage() throws Exception {
        // Given Satish has already reserved SGD 300.00 of PayNow today under the rule set's SGD 5,000.00 limit
        payNow("s1", 30_000).andExpect(status().isCreated());
        String id = propose("p1", 50_000, 50_000);
        // A proposal alone changes nothing: another SGD 300.00 still passes
        payNow("s2", 30_000).andExpect(status().isCreated());
        jdbc.sql("TRUNCATE pay_limit_counter, pay_limit_reservation").update();
        payNow("s3", 30_000).andExpect(status().isCreated());

        // When the second operator approves a SGD 500.00 daily cap
        approve(id, CHECKER, "a1", "\"1\"").andExpect(status().isOk()).andExpect(header().string("ETag", "\"2\""))
                .andExpect(jsonPath("$.status").value("APPROVED")).andExpect(jsonPath("$.decidedBy").value("op-checker"));

        // Then the next payment of SGD 300.00 is refused, telling Satish the limit and what is left, with no internal code
        String detail = payNow("s4", 30_000).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("LIMIT_EXCEEDED"))
                .andReturn().getResponse().getContentAsString();
        assertThat((String) com.jayway.jsonpath.JsonPath.read(detail, "$.detail"))
                .isEqualTo("This payment is over your daily limit of SGD 500.00 for this type of payment. "
                        + "You have SGD 200.00 left today.");
        // and a payment that fits is still accepted
        payNow("s5", 20_000).andExpect(status().isCreated());

        mvc.perform(get("/api/v1/bank-limit-caps").with(CHECKER)).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data[0].limitType").value("SG_P2P"))
                .andExpect(jsonPath("$.data[0].dailyLimit.amountMinor").value(50_000))
                .andExpect(jsonPath("$.data[0].approvedBy").value("op-checker"));
    }

    @Test
    void aPerPaymentCapRefusesASinglePaymentOverIt() throws Exception {
        String id = propose("p1", 100_000, 25_000);
        approve(id, CHECKER, "a1", "\"1\"").andExpect(status().isOk());

        String detail = payNow("s1", 30_000).andExpect(status().isUnprocessableEntity())
                .andReturn().getResponse().getContentAsString();
        assertThat((String) com.jayway.jsonpath.JsonPath.read(detail, "$.detail"))
                .isEqualTo("This payment is over the SGD 250.00 limit for a single payment of this type.");
        payNow("s2", 25_000).andExpect(status().isCreated());
    }

    @Test
    void aRejectedChangeLeavesTheCurrentLimitAndCannotBeApprovedLater() throws Exception {
        String id = propose("p1", 10_000, 10_000);

        mvc.perform(post("/api/v1/bank-limit-changes/" + id + ":reject").with(CHECKER).header("Idempotency-Key", "r1")
                        .header("If-Match", "\"1\"").contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Too tight for retail\"}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("REJECTED")).andExpect(jsonPath("$.decisionReason").value("Too tight for retail"));

        payNow("s1", 30_000).andExpect(status().isCreated());
        approve(id, CHECKER, "a1", "\"2\"").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BANK_LIMIT_CHANGE_STATE_CONFLICT"));
    }

    @Test
    void aStaleIfMatchGets412AndAMissingOneGets428() throws Exception {
        String id = propose("p1", 50_000, 50_000);

        approve(id, CHECKER, "a1", "\"7\"").andExpect(status().isPreconditionFailed())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        mvc.perform(post("/api/v1/bank-limit-changes/" + id + ":approve").with(CHECKER).header("Idempotency-Key", "a2"))
                .andExpect(status().isPreconditionRequired());
        assertThat(jdbc.sql("SELECT count(*) FROM pay_bank_limit_cap").query(Integer.class).single()).isZero();
    }

    @Test
    void everyStepIsInTheAuditTrailWithBothUsersAndEmitsAnEvent() throws Exception {
        String approved = propose("p1", 50_000, 50_000);
        approve(approved, CHECKER, "a1", "\"1\"").andExpect(status().isOk());
        String rejected = propose("p2", 40_000, 40_000);
        mvc.perform(post("/api/v1/bank-limit-changes/" + rejected + ":reject").with(CHECKER).header("Idempotency-Key", "r1")
                .header("If-Match", "\"1\"").contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"No\"}"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/v1/payment-control-audits").with(CHECKER)).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data.length()").value(4));
        List<String> actions = jdbc.sql("SELECT action || ':' || actor FROM pay_control_audit ORDER BY occurred_at, audit_id")
                .query(String.class).list();
        assertThat(actions).containsExactlyInAnyOrder("BANK_LIMIT_PROPOSED:op-maker", "BANK_LIMIT_APPROVED:op-checker",
                "BANK_LIMIT_PROPOSED:op-maker", "BANK_LIMIT_REJECTED:op-checker");
        assertThat(jdbc.sql("SELECT reason FROM pay_control_audit WHERE action = 'BANK_LIMIT_APPROVED'")
                .query(String.class).single()).contains("proposed by op-maker").contains("decided by op-checker");
        assertThat(events("payments.control.limit-cap-proposed.v1")).isEqualTo(2);
        assertThat(events("payments.control.limit-cap-approved.v1")).isEqualTo(1);
        assertThat(events("payments.control.limit-cap-rejected.v1")).isEqualTo(1);

        // The trail cannot be rewritten
        assertThatThrownBy(() -> jdbc.sql("UPDATE pay_control_audit SET actor = 'someone-else'").update())
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM pay_control_audit").update()).hasMessageContaining("append-only");
    }

    @Test
    void aReplayedProposalReturnsTheOriginalAndOtherTenantsSeeNothing() throws Exception {
        String id = propose("p1", 50_000, 50_000);

        mvc.perform(post("/api/v1/bank-limit-changes").with(MAKER).header("Idempotency-Key", "p1")
                        .contentType(MediaType.APPLICATION_JSON).content(proposal(50_000, 50_000)))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(header().string("Idempotency-Replayed", "true")).andExpect(jsonPath("$.changeId").value(id));
        mvc.perform(post("/api/v1/bank-limit-changes").with(MAKER).header("Idempotency-Key", "p1")
                        .contentType(MediaType.APPLICATION_JSON).content(proposal(99_000, 50_000)))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSE_MISMATCH"));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_bank_limit_change").query(Integer.class).single()).isEqualTo(1);

        mvc.perform(get("/api/v1/bank-limit-changes").with(operator("bank-b", "op-other")))
                .andExpect(jsonPath("$.data.length()").value(0));
        approve(id, OperatorTokens.checker("bank-b", "op-other"), "a1", "\"1\"").andExpect(status().isNotFound());
    }

    @Test
    void aProposalWithAPerPaymentLimitAboveTheDailyLimitIsRefused() throws Exception {
        mvc.perform(post("/api/v1/bank-limit-changes").with(MAKER).header("Idempotency-Key", "p1")
                        .contentType(MediaType.APPLICATION_JSON).content(proposal(10_000, 20_000)))
                .andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    private void approvedCap(String channel, String key, long dailyMinor, long perPaymentMinor) throws Exception {
        String body = mvc.perform(post("/api/v1/bank-limit-changes").with(MAKER).header("Idempotency-Key", "p-" + key)
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"limitType":"SG_P2P","channel":"%s","dailyLimit":{"currency":"SGD","amountMinor":%d},
                                 "perPaymentLimit":{"currency":"SGD","amountMinor":%d},"reason":"Scam wave on mobile"}"""
                                .formatted(channel, dailyMinor, perPaymentMinor)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        approve(com.jayway.jsonpath.JsonPath.read(body, "$.changeId"), CHECKER, "a-" + key, "\"1\"").andExpect(status().isOk());
    }

    private ResultActions payNowOn(String channel, String key, long amountMinor) throws Exception {
        return mvc.perform(post("/api/v1/limit-reservations").with(MAKER).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"partyId":"%s","limitType":"SG_P2P","paymentId":"pmt_%s","reservationKey":"rk-%s","channel":"%s",
                         "amount":{"currency":"SGD","amountMinor":%d},"limit":{"currency":"SGD","amountMinor":500000},
                         "ttlSeconds":900}""".formatted(SATISH, key, key, channel, amountMinor)));
    }

    @Test
    void aMobileCapRefusesAMobilePaymentAndNotAWebOne() throws Exception {
        // Given the bank caps PayNow on mobile at SGD 250.00 a payment and has no cap for web
        approvedCap("MOBILE", "m", 100_000, 25_000);

        // Then SGD 300.00 on mobile is refused and the same on web passes
        payNowOn("MOBILE", "s1", 30_000).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("LIMIT_EXCEEDED"));
        payNowOn("WEB", "s2", 30_000).andExpect(status().isCreated());
    }

    @Test
    void aReservationWithNoChannelIsCheckedAgainstTheStrictestChannelCapAndTheAllCap() throws Exception {
        // Given a MOBILE cap of SGD 250.00 a payment and a WEB cap of SGD 400.00 a payment
        approvedCap("MOBILE", "m", 100_000, 25_000);
        approvedCap("WEB", "w", 100_000, 40_000);

        // Then a caller that names no channel is held to SGD 250.00, so it can never be the looser path
        payNow("s1", 30_000).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("LIMIT_EXCEEDED"));
        payNow("s2", 25_000).andExpect(status().isCreated());
        // and the web channel keeps its own, looser cap
        payNowOn("WEB", "s3", 30_000).andExpect(status().isCreated());
    }

    @Test
    void aCapForAnUnknownChannelIsRefusedAndSoIsAReservationOnOne() throws Exception {
        mvc.perform(post("/api/v1/bank-limit-changes").with(MAKER).header("Idempotency-Key", "typo").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"limitType":"SG_P2P","channel":"MOBLE","dailyLimit":{"currency":"SGD","amountMinor":100000},
                                 "perPaymentLimit":{"currency":"SGD","amountMinor":25000},"reason":"Typo"}"""))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        payNowOn("ATM", "s1", 10_000).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void theReservationEventNamesTheChannelAndTheDailyLimitThatApplied() throws Exception {
        approvedCap("MOBILE", "m", 50_000, 25_000);
        payNowOn("MOBILE", "s1", 10_000).andExpect(status().isCreated());
        var data = jdbc.sql("SELECT payload->'data'->>'channel' AS channel, (payload->'data'->'appliedDailyLimit'->>'amountMinor')::bigint AS applied "
                + "FROM pay_outbox WHERE event_type = 'payments.limit.reserved.v1'").query().singleRow();
        assertThat(data.get("channel")).isEqualTo("MOBILE");
        assertThat(data.get("applied")).isEqualTo(50_000L);
    }

    @Test
    void theChannelCapAndTheAllCapBothApplyAndTheStricterWins() throws Exception {
        // Given an ALL cap of SGD 200.00 a payment and a MOBILE cap of SGD 400.00 a payment
        approvedCap("ALL", "all", 100_000, 20_000);
        approvedCap("MOBILE", "mob", 100_000, 40_000);

        // Then SGD 300.00 is refused on mobile too, because the ALL cap is stricter
        payNowOn("MOBILE", "s1", 30_000).andExpect(status().isUnprocessableEntity());
        payNowOn("WEB", "s2", 30_000).andExpect(status().isUnprocessableEntity());
        payNowOn("MOBILE", "s3", 20_000).andExpect(status().isCreated());
    }

    /** #628: which limit refused is told apart, so the customer is never told "today" about a limit for one payment. */
    private static String refusedBy(ResultActions refused) throws Exception {
        String body = refused.andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("LIMIT_EXCEEDED")).andExpect(jsonPath("$.violations[0].field").value("amount"))
                .andReturn().getResponse().getContentAsString();
        return com.jayway.jsonpath.JsonPath.read(body, "$.violations[0].code");
    }

    private ResultActions position(String channel) throws Exception {
        var get = get("/api/v1/limit-counters").with(CHECKER).param("partyId", SATISH).param("limitType", "SG_P2P");
        return mvc.perform(channel == null ? get : get.param("channel", channel)).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC));
    }

    @Test
    void aRefusalSaysWhetherTheLimitForOnePaymentOrTheDayRefusedIt() throws Exception {
        // Given a cap of SGD 500.00 a day and SGD 200.00 for one payment
        approvedCap("ALL", "all", 50_000, 20_000);
        // Then SGD 210.00 is over the limit for one payment
        assertThat(refusedBy(payNow("s1", 21_000))).isEqualTo("PER_PAYMENT_LIMIT_EXCEEDED");
        // and with SGD 400.00 used, SGD 150.00 is over the day
        payNow("s2", 20_000).andExpect(status().isCreated());
        payNow("s3", 20_000).andExpect(status().isCreated());
        assertThat(refusedBy(payNow("s4", 15_000))).isEqualTo("DAILY_LIMIT_EXCEEDED");
        // and SGD 210.00 is over both: the day is named, because only SGD 100.00 is left of it
        assertThat(refusedBy(payNow("s5", 21_000))).isEqualTo("DAILY_LIMIT_EXCEEDED");
    }

    @Test
    void theStrictestCapForOnePaymentIsTheOneNamed() throws Exception {
        approvedCap("ALL", "all", 100_000, 40_000);
        approvedCap("MOBILE", "mob", 100_000, 20_000);

        payNowOn("MOBILE", "s1", 50_000).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.detail").value("This payment is over the SGD 200.00 limit for a single payment of this type."));
    }

    @Test
    void theCounterReadGivesTheStrictestCapsOfTheChannelAndTheCustomersOwnLimit() throws Exception {
        // With no cap and no limit of the customer's own, the limits object is there and empty
        position("WEB").andExpect(jsonPath("$.limits").isMap()).andExpect(jsonPath("$.limits").isEmpty());

        approvedCap("ALL", "all", 100_000, 40_000);
        approvedCap("MOBILE", "mob", 50_000, 45_000);
        jdbc.sql("INSERT INTO pay_customer_limit (tenant_id, party_id, limit_type, currency, daily_minor, version, updated_at) "
                + "VALUES ('bank-a', ?, 'SG_P2P', 'SGD', 30000, 1, now())").param(SATISH).update();
        payNowOn("WEB", "s1", 10_000).andExpect(status().isCreated());

        position("WEB").andExpect(jsonPath("$.reservedTotal.amountMinor").value(10_000))
                .andExpect(jsonPath("$.limits.bankDaily.amountMinor").value(100_000))
                .andExpect(jsonPath("$.limits.bankPerPayment.amountMinor").value(40_000))
                .andExpect(jsonPath("$.limits.customerDaily.amountMinor").value(30_000));
        position("MOBILE").andExpect(jsonPath("$.limits.bankDaily.amountMinor").value(50_000))
                .andExpect(jsonPath("$.limits.bankPerPayment.amountMinor").value(40_000));
        // No channel fails closed, as the reservation does: every cap applies
        position(null).andExpect(jsonPath("$.limits.bankDaily.amountMinor").value(50_000));
    }

    // ---- #641: a bill has one name in the app and the back office (SG_BILL) and another in the limit rules (BILL_PAYMENT) ----

    private String proposeFor(String key, String limitType, long dailyMinor, long perPaymentMinor) throws Exception {
        String body = mvc.perform(post("/api/v1/bank-limit-changes").with(MAKER).header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(proposal(dailyMinor, perPaymentMinor).replace("SG_P2P", limitType)))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC)).andReturn().getResponse().getContentAsString();
        return com.jayway.jsonpath.JsonPath.read(body, "$.changeId");
    }

    /** Satish pays SP Group; the process reserves under the limit type the bill rule returns, S$10,000 a day. */
    private ResultActions payBill(String key, String limitType, long amountMinor) throws Exception {
        return mvc.perform(post("/api/v1/limit-reservations").with(MAKER).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"partyId":"%s","limitType":"%s","paymentId":"pmt_%s","reservationKey":"rk-%s","channel":"MOBILE",
                         "amount":{"currency":"SGD","amountMinor":%d},"limit":{"currency":"SGD","amountMinor":1000000},
                         "ttlSeconds":900}""".formatted(SATISH, limitType, key, key, amountMinor)));
    }

    /** A cap as a release before #641 stored it: under the name the back-office form sent. */
    private void storedCap(String limitType, String channel, long dailyMinor, long perPaymentMinor) {
        jdbc.sql("""
                INSERT INTO pay_bank_limit_cap (tenant_id, limit_type, channel, currency, daily_minor, per_payment_minor, change_id,
                    approved_by, approved_at) VALUES ('bank-a', ?, ?, 'SGD', ?, ?, 'bcc_old', 'op-checker', now())""")
                .params(limitType, channel, dailyMinor, perPaymentMinor).update();
    }

    @Test
    void aBankCapOnBillsRefusesABillOverIt() throws Exception {
        approve(proposeFor("p1", "SG_BILL", 500_000, 1_000), CHECKER, "a1", "\"1\"").andExpect(status().isOk());

        payBill("b1", "BILL_PAYMENT", 2_000).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.detail").value("This payment is over the SGD 10.00 limit for a single payment of this type."));
        payBill("b2", "BILL_PAYMENT", 1_000).andExpect(status().isCreated());
    }

    @Test
    void aBillCapStoredUnderTheOldNameStillAppliesAndTheStricterOfTwoWins() throws Exception {
        storedCap("SG_BILL", "ALL", 500_000, 1_000);
        payBill("b1", "BILL_PAYMENT", 2_000).andExpect(status().isUnprocessableEntity());

        storedCap("BILL_PAYMENT", "ALL", 500_000, 500);
        payBill("b2", "BILL_PAYMENT", 800).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.detail").value("This payment is over the SGD 5.00 limit for a single payment of this type."));

        // A channel cap stored under the old name holds for that channel too
        jdbc.sql("TRUNCATE pay_bank_limit_cap").update();
        storedCap("SG_BILL", "MOBILE", 500_000, 1_000);
        payBill("b3", "BILL_PAYMENT", 2_000).andExpect(status().isUnprocessableEntity());
    }

    @Test
    void aNewBillCapReplacesTheOneStoredUnderTheOldName() throws Exception {
        storedCap("SG_BILL", "ALL", 500_000, 1_000);
        storedCap("SG_BILL", "WEB", 500_000, 700);

        approve(proposeFor("p1", "BILL_PAYMENT", 500_000, 5_000), CHECKER, "a1", "\"1\"").andExpect(status().isOk());

        // The bank raised the cap to S$50: the old S$10 must not keep refusing. The WEB cap is another cap and stays.
        payBill("b1", "BILL_PAYMENT", 2_000).andExpect(status().isCreated());
        assertThat(jdbc.sql("SELECT limit_type || '/' || channel FROM pay_bank_limit_cap ORDER BY channel").query(String.class).list())
                .containsExactly("BILL_PAYMENT/ALL", "SG_BILL/WEB");
    }

    @Test
    void aProposalWaitingUnderTheOldNameBecomesTheBillCap() throws Exception {
        String id = proposeFor("p1", "BILL_PAYMENT", 500_000, 1_000);
        jdbc.sql("UPDATE pay_bank_limit_change SET limit_type = 'SG_BILL'").update();
        approve(id, CHECKER, "a1", "\"1\"").andExpect(status().isOk());

        assertThat(jdbc.sql("SELECT limit_type FROM pay_bank_limit_cap").query(String.class).list()).containsExactly("BILL_PAYMENT");
        payBill("b1", "BILL_PAYMENT", 2_000).andExpect(status().isUnprocessableEntity());
    }

    @Test
    void aBillCountsOnceWhicheverNameTheCallerUses() throws Exception {
        payBill("b1", "SG_BILL", 2_000).andExpect(status().isCreated()).andExpect(jsonPath("$.limitType").value("BILL_PAYMENT"));
        payBill("b2", "BILL_PAYMENT", 3_000).andExpect(status().isCreated());

        assertThat(jdbc.sql("SELECT limit_type || ':' || reserved_minor FROM pay_limit_counter").query(String.class).list())
                .containsExactly("BILL_PAYMENT:5000");
    }

    @Test
    void aCapOnPaymentsToAnAccountAtAnotherBankHoldsForPayAnyone() throws Exception {
        // The app's type is SG_FAST_ACCOUNT; its limit rule returns SG_FAST
        approve(proposeFor("p1", "SG_FAST_ACCOUNT", 500_000, 1_000), CHECKER, "a1", "\"1\"").andExpect(status().isOk());
        payBill("f1", "SG_FAST", 2_000).andExpect(status().isUnprocessableEntity());
    }

    /** A space around the name must not hide the limit the approval replaces: the checker would read a loosening as a new limit. */
    @Test
    void aSpaceAroundTheNameDoesNotHideTheLimitAnApprovalReplaces() throws Exception {
        String[][] names = {{" SG_BILL", "BILL_PAYMENT"}, {"SG_BILL ", "BILL_PAYMENT"}, {" SG_FAST_ACCOUNT", "SG_FAST"},
                {"SG_INTERNAL_OWN ", "INTERNAL_TRANSFER"}, {" BILL_PAYMENT ", "BILL_PAYMENT"}};
        for (int i = 0; i < names.length; i++) {
            String id = proposeFor("p" + i, names[i][0], 500_000, 500_000);
            assertThat(jdbc.sql("SELECT limit_type FROM pay_bank_limit_change WHERE change_id = ?").param(id).query(String.class).single())
                    .as("'" + names[i][0] + "'").isEqualTo(names[i][1]);
        }
        payBill("b1", " SG_BILL", 2_000).andExpect(status().isCreated()).andExpect(jsonPath("$.limitType").value("BILL_PAYMENT"));
        mvc.perform(get("/api/v1/limit-counters").with(MAKER).param("partyId", SATISH).param("limitType", " SG_BILL").param("currency", "SGD"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.reservedTotal.amountMinor").value(2_000));
    }

    /** A limit on a name no payment counts under would be listed as in force and never apply. */
    @Test
    void aLimitOnATypeNoPaymentCountsUnderIsRefused() throws Exception {
        for (String unknown : new String[] {"sg_bill", "BILL_PAYMNT", "UNSUPPORTED"}) {
            mvc.perform(post("/api/v1/bank-limit-changes").with(MAKER).header("Idempotency-Key", "p-" + unknown)
                            .contentType(MediaType.APPLICATION_JSON).content(proposal(500_000, 1_000).replace("SG_P2P", unknown)))
                    .andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC));
        }
        assertThat(jdbc.sql("SELECT count(*) FROM pay_bank_limit_change").query(Integer.class).single()).isZero();
        assertThat(auditRows("BANK_LIMIT_PROPOSED")).isZero();
    }

    /** The approval screen shows the change next to the limit in force: both answers use one name and the figures that really apply. */
    @Test
    void theCheckerSeesTheLimitThatAppliesWhicheverNamesAreStored() throws Exception {
        storedCap("BILL_PAYMENT", "ALL", 400_000, 1_000);
        storedCap("SG_BILL", "ALL", 300_000, 2_000);
        storedCap("SG_FAST_ACCOUNT", "WEB", 500_000, 700);
        String id = proposeFor("p1", "BILL_PAYMENT", 500_000, 500_000);
        jdbc.sql("UPDATE pay_bank_limit_change SET limit_type = 'SG_BILL'").update();

        mvc.perform(get("/api/v1/bank-limit-changes/" + id).with(CHECKER)).andExpect(status().isOk())
                .andExpect(jsonPath("$.limitType").value("BILL_PAYMENT"));
        mvc.perform(get("/api/v1/bank-limit-changes").with(CHECKER).param("status", "PENDING_APPROVAL")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].limitType").value("BILL_PAYMENT"));
        mvc.perform(get("/api/v1/bank-limit-caps").with(CHECKER)).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].limitType").value("BILL_PAYMENT"))
                .andExpect(jsonPath("$.data[0].dailyLimit.amountMinor").value(300_000))
                .andExpect(jsonPath("$.data[0].perPaymentLimit.amountMinor").value(1_000))
                .andExpect(jsonPath("$.data[1].limitType").value("SG_FAST"));

        approve(id, CHECKER, "a1", "\"1\"").andExpect(status().isOk());

        // The trail names what the approval took away
        assertThat(jdbc.sql("SELECT reason FROM pay_control_audit WHERE action = 'BANK_LIMIT_APPROVED'").query(String.class).single())
                .contains("replaces BILL_PAYMENT daily 400000 per payment 1000 SGD minor, SG_BILL daily 300000 per payment 2000 SGD minor");
    }

    // ---- the update of a running bank: this release is up, the old rule set still answers INTERNAL_TRANSFER, S$3,000, for a bill ----

    private void order(String key, String paymentType, long amountMinor) {
        jdbc.sql("""
                INSERT INTO pay_order (tenant_id, payment_id, payment_type, party_id, debtor_account_id, creditor_account_id, amount_minor,
                    currency, uetr, status, business_date, created_at)
                VALUES ('bank-a', ?, ?, ?, 'acc_1', 'acc_2', ?, 'SGD', ?, 'VALIDATED', current_date, now())""")
                .params("pmt_" + key, paymentType, SATISH, amountMinor, "uetr-" + key).update();
    }

    private ResultActions underTheOldRules(String key, String paymentType, long amountMinor) throws Exception {
        order(key, paymentType, amountMinor);
        return mvc.perform(post("/api/v1/limit-reservations").with(MAKER).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"partyId":"%s","limitType":"INTERNAL_TRANSFER","paymentId":"pmt_%s","reservationKey":"rk-%s","channel":"MOBILE",
                         "amount":{"currency":"SGD","amountMinor":%d},"limit":{"currency":"SGD","amountMinor":300000},
                         "ttlSeconds":900}""".formatted(SATISH, key, key, amountMinor)));
    }

    @Test
    void aBillCountsUnderBillsAndMeetsItsBankLimitBeforeTheNewRulesArePublished() throws Exception {
        underTheOldRules("b1", "SG_BILL", 200_000).andExpect(status().isCreated()).andExpect(jsonPath("$.limitType").value("BILL_PAYMENT"));
        underTheOldRules("t1", "SG_INTERNAL_OWN", 100_000).andExpect(status().isCreated());
        // The old rules' S$3,000 a day still holds for bills
        assertThat(refusedBy(underTheOldRules("b2", "SG_BILL", 150_000))).isEqualTo("DAILY_LIMIT_EXCEEDED");
        // The rules are published: what was used in between is counted, once
        payBill("b3", "BILL_PAYMENT", 100_000).andExpect(status().isCreated()).andExpect(jsonPath("$.reservedTotal.amountMinor").value(300_000));
        assertThat(jdbc.sql("SELECT limit_type || ':' || reserved_minor FROM pay_limit_counter ORDER BY 1").query(String.class).list())
                .containsExactly("BILL_PAYMENT:300000", "INTERNAL_TRANSFER:100000");
    }

    @Test
    void theBankLimitOnBillsHoldsBeforeTheNewRulesArePublished() throws Exception {
        storedCap("BILL_PAYMENT", "ALL", 500_000, 1_000);
        assertThat(refusedBy(underTheOldRules("b1", "SG_BILL", 2_000))).isEqualTo("PER_PAYMENT_LIMIT_EXCEEDED");
        // Own transfers do not meet the limit on bills
        underTheOldRules("t1", "SG_INTERNAL_OWN", 2_000).andExpect(status().isCreated());
    }

    /** Only a name listed as another name of a limit is moved; which limit the other types share stays the rule set's decision. */
    @Test
    void aTypeWithoutAnotherNameCountsWhereTheRuleSetSays() throws Exception {
        underTheOldRules("t1", "SG_INTERNAL_THIRD_PARTY", 100_000).andExpect(status().isCreated())
                .andExpect(jsonPath("$.limitType").value("INTERNAL_TRANSFER"));
    }

    @Test
    void anOrderOfAnotherBankDoesNotChangeWhereAPaymentCounts() throws Exception {
        order("x1", "SG_BILL", 1_000);
        jdbc.sql("UPDATE pay_order SET tenant_id = 'bank-b'").update();
        mvc.perform(post("/api/v1/limit-reservations").with(MAKER).header("Idempotency-Key", "x1").contentType(MediaType.APPLICATION_JSON).content("""
                {"partyId":"%s","limitType":"INTERNAL_TRANSFER","paymentId":"pmt_x1","reservationKey":"rk-x1",
                 "amount":{"currency":"SGD","amountMinor":1000},"limit":{"currency":"SGD","amountMinor":300000},"ttlSeconds":900}""".formatted(SATISH)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.limitType").value("INTERNAL_TRANSFER"));
    }
}
