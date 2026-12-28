package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.web.Ulid;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.port.in.StandingInstructionUseCase;
import com.horus.bap.payments.application.port.out.CoreHolds;
import com.horus.bap.payments.application.port.out.CustomerStepUp;
import com.horus.bap.payments.application.port.out.PaymentHub;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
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
 * Scheduled and recurring payments (#311, #312, D-089, D-111): a weekend date moves to Monday, an order starts on its day and not
 * before, the customer cancels only their own scheduled order, a plan keeps its own dates, each occurrence is announced once and a
 * skipped or stopped occurrence is not paid. The clock is moved by the test; the jobs are off and their work is called directly.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false",
        "payments.scheduling.activation.enabled=false", "payments.scheduling.occurrences.enabled=false"})
@AutoConfigureMockMvc
class ScheduledPaymentsApiTest {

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

    /** A clock the test moves; 10:00 in Singapore on Wednesday 16 December 2026 to start. */
    static final AtomicReference<Instant> NOW = new AtomicReference<>();

    @TestConfiguration
    static class Config {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("tests use the jwt() post processor");
            };
        }

        @Bean
        @Primary
        Clock movableClock() {
            return new Clock() {
                @Override
                public ZoneId getZone() {
                    return ZoneOffset.UTC;
                }

                @Override
                public Clock withZone(ZoneId zone) {
                    return this;
                }

                @Override
                public Instant instant() {
                    return NOW.get();
                }
            };
        }
    }

    static final String SPEC = "api/openapi.yaml";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired OrderV2UseCase orders;
    @Autowired org.springframework.transaction.support.TransactionTemplate tx;
    @Autowired StandingInstructionUseCase instructions;
    @MockitoBean PaymentHub hub;
    @MockitoBean CoreHolds holds;
    @MockitoBean CustomerStepUp stepUp;
    @MockitoBean com.horus.bap.payments.application.port.out.CoreAccounts core;

    @BeforeEach
    void setUp() {
        NOW.set(day("2026-12-16"));
        jdbc.sql("TRUNCATE pay_order, pay_idempotency, pay_outbox, pay_standing_instruction, pay_step_up_use, pay_alert CASCADE").update();
        reset(stepUp);
        accountBelongsTo("C-1001"); // the plans here go to the customer's own second account unless a test says otherwise
    }

    /** Who owns the credited account; the debited one is the customer's own. */
    private void accountBelongsTo(String party) {
        owner("acc_01JD00000000000000000000A1", "C-1001");
        owner("100-300001-1", party);
    }

    private void owner(String account, String party) {
        when(core.facts("bank-a", account)).thenReturn(java.util.Optional.of(new com.horus.bap.payments.domain.model.AccountFacts(
                account, party, "SAVINGS", "SGD", "ACTIVE", java.util.List.of())));
    }

    /** 10:00 in Singapore on the date. */
    static Instant day(String date) {
        return Instant.parse(date + "T02:00:00Z");
    }

    static RequestPostProcessor service() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payments.write"), new SimpleGrantedAuthority("SCOPE_svc:payments.read"));
    }

    /** payments-bff-svc as the realm issues it: the customer-facing scopes and svc:on-behalf, never svc:payments.read or write (#317). */
    static RequestPostProcessor bff() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.customer.read"),
                new SimpleGrantedAuthority("SCOPE_svc:payments.customer.write"), new SimpleGrantedAuthority("SCOPE_svc:on-behalf"));
    }

    private static final String TO_AN_ACCOUNT = "{\"kind\":\"ACCOUNT\",\"accountNumber\":\"100-300001-1\"}";
    private static final String TO_A_BILLER = "{\"kind\":\"BILLER\",\"billerCode\":\"SP-SERVICES\",\"billReference\":\"8812345678\"}";

    private ResultActions create(String paymentId, String type, String date, String schedule) throws Exception {
        String body = """
                {"paymentId":"%s","paymentType":"%s","partyId":"C-1001",
                 "debtorAccount":{"accountId":"acc_01JD00000000000000000000A1","name":"Tan Wei Ming"},
                 "amount":{"currency":"SGD","amountMinor":50000},
                 "creditor":%s,
                 "uetr":"%s","endToEndId":"E2E%s"%s%s}"""
                .formatted(paymentId, type, "SG_BILL".equals(type) ? TO_A_BILLER : TO_AN_ACCOUNT, UUID.randomUUID(), paymentId.substring(4, 20),
                        date == null ? "" : ",\"requestedExecutionDate\":\"" + date + "\"",
                        schedule == null ? "" : ",\"schedule\":" + schedule);
        return mvc.perform(post("/api/v2/payment-orders").with(service()).header("Idempotency-Key", "k-" + paymentId)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions send(String path, String key, String body) throws Exception {
        return mvc.perform(post(path).with(service()).header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private String statusOf(String paymentId) {
        return jdbc.sql("SELECT status FROM pay_order WHERE payment_id = ?").param(paymentId).query(String.class).single();
    }

    private int events(String type) {
        return jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type = ?").param(type).query(Integer.class).single();
    }

    /** The alerts the customer has, as "KIND: words"; each one also left as one event. */
    private java.util.List<String> alerts() {
        var told = jdbc.sql("SELECT kind || ': ' || body FROM pay_alert ORDER BY created_at, alert_id").query(String.class).list();
        assertThat(events("payments.alert.raised.v1")).isEqualTo(told.size());
        return told;
    }

    private static String pmt() {
        return Ulid.prefixed("pmt");
    }

    private static final String MONTHLY_3 = "{\"recurrence\":{\"frequency\":\"MONTHLY\",\"interval\":1,\"count\":3,\"businessDayRule\":\"FOLLOWING\"}}";

    @Test
    void aSaturdayDateMovesToMondayAndTheOrderStartsOnItsDayAndNotBefore() throws Exception {
        String id = pmt();
        create(id, "SG_INTERNAL_OWN", "2026-12-19", null).andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("SCHEDULED")).andExpect(jsonPath("$.requestedExecutionDate").value("2026-12-21"));
        assertThat(events("payments.order.scheduled.v2")).isEqualTo(1);

        NOW.set(day("2026-12-20")); // the Sunday in between
        assertThat(orders.activateDue(10)).isZero();
        assertThat(statusOf(id)).isEqualTo("SCHEDULED");

        NOW.set(day("2026-12-21"));
        assertThat(orders.activateDue(10)).isEqualTo(1);
        assertThat(statusOf(id)).isEqualTo("INITIATED");
        assertThat(events("payments.order.activated.v2")).isEqualTo(1);
        assertThat(orders.activateDue(10)).isZero(); // a second run starts nothing twice
        assertThat(events("payments.order.activated.v2")).isEqualTo(1);
    }

    @Test
    void aTypeThatDoesNotScheduleRefusesADateAndAPastDateIsRefused() throws Exception {
        create(pmt(), "SG_FAST", "2026-12-23", null).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("SCHEDULE_NOT_ALLOWED"));
        create(pmt(), "SG_FAST", null, MONTHLY_3).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("SCHEDULE_NOT_ALLOWED"));
        create(pmt(), "SG_INTERNAL_OWN", "2026-12-15", null).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("EXECUTION_DATE_IN_PAST"));
        create(pmt(), "SG_INTERNAL_OWN", "2028-12-15", null).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("EXECUTION_DATE_TOO_FAR"));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_order").query(Long.class).single()).isZero();
    }

    @Test
    void onlyTheOwnerCancelsAScheduledOrderAndOnlyBeforeItStarts() throws Exception {
        String id = pmt();
        create(id, "SG_INTERNAL_OWN", "2026-12-23", null).andExpect(status().isCreated());
        String started = pmt();
        create(started, "SG_INTERNAL_OWN", "2026-12-23", null).andExpect(status().isCreated());

        send("/api/v2/payment-orders/" + id + ":cancel", "c1", "{\"partyId\":\"C-2002\"}").andExpect(status().isNotFound());
        assertThat(statusOf(id)).isEqualTo("SCHEDULED");

        send("/api/v2/payment-orders/" + id + ":cancel", "c2", "{\"partyId\":\"C-1001\"}").andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.status").value("REJECTED"))
                .andExpect(jsonPath("$.reasonCode").value("CANCELLED_BY_CUSTOMER"));
        assertThat(events("payments.order.cancelled.v2")).isEqualTo(1);
        // Cancelling again, with a new key, is the same answer and no second event (a customer who taps twice is not refused).
        send("/api/v2/payment-orders/" + id + ":cancel", "c3", "{\"partyId\":\"C-1001\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"));
        assertThat(events("payments.order.cancelled.v2")).isEqualTo(1);

        NOW.set(day("2026-12-23"));
        assertThat(orders.activateDue(10)).isEqualTo(1); // the cancelled order never starts; the other one does
        assertThat(statusOf(id)).isEqualTo("REJECTED");
        send("/api/v2/payment-orders/" + started + ":cancel", "c4", "{\"partyId\":\"C-1001\"}").andExpect(status().isConflict());
    }

    @Test
    void aPlanKeepsItsOwnDatesAnnouncesEachOccurrenceOnceAndTheCustomerCanSkipAndStop() throws Exception {
        String first = pmt();
        // 30 Dec 2026 is a Wednesday; the plan is monthly, three runs. Run 2 falls on Saturday 30 Jan and moves to Monday 1 Feb; run 3
        // falls on Sunday 28 Feb and moves to Monday 1 Mar. The plan's own dates stay the 30th and the 28th.
        String body = create(first, "SG_INTERNAL_OWN", "2026-12-30", MONTHLY_3).andExpect(status().isCreated())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.schedule.occurrence").value(1))
                .andExpect(jsonPath("$.schedule.standingInstructionId").exists()).andReturn().getResponse().getContentAsString();
        String sti = com.jayway.jsonpath.JsonPath.read(body, "$.schedule.standingInstructionId");
        assertThat(events("payments.standing-instruction.created.v1")).isEqualTo(1);

        mvc.perform(get("/api/v1/standing-instructions/" + sti).param("partyId", "C-1001").with(service()))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.nextOccurrence").value(1)).andExpect(jsonPath("$.nextRun").value("2026-12-30"))
                .andExpect(jsonPath("$.firstDate").value("2026-12-30"));
        startFirst("2026-12-30");
        mvc.perform(get("/api/v1/standing-instructions/" + sti).param("partyId", "C-1001").with(service()))
                .andExpect(jsonPath("$.nextOccurrence").value(2)).andExpect(jsonPath("$.nextRun").value("2027-02-01"));
        mvc.perform(get("/api/v1/standing-instructions/" + sti).param("partyId", "C-2002").with(service())).andExpect(status().isNotFound());

        NOW.set(day("2027-01-31"));
        assertThat(instructions.announceDue(10)).isZero();
        NOW.set(day("2027-02-01"));
        assertThat(instructions.announceDue(10)).isEqualTo(1);
        assertThat(instructions.announceDue(10)).isZero(); // the same occurrence is never announced twice
        String payload = jdbc.sql("SELECT payload::text FROM pay_outbox WHERE event_type = 'payments.standing-instruction.occurrence-due.v1'")
                .query(String.class).single();
        assertThat(payload).contains("\"occurrence\": 2").contains("\"executionDate\": \"2027-02-01\"")
                .contains("\"planDate\": \"2027-01-30\"").doesNotContain("100-300001-1");

        // Skipping the next one (run 3) leaves the plan with nothing more to pay, so it is complete.
        send("/api/v1/standing-instructions/" + sti + ":skip", "s1", "{\"partyId\":\"C-2002\"}").andExpect(status().isNotFound());
        send("/api/v1/standing-instructions/" + sti + ":skip", "s2", "{\"partyId\":\"C-1001\"}").andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.status").value("COMPLETED"));
        assertThat(events("payments.standing-instruction.skipped.v1")).isEqualTo(1);
        send("/api/v1/standing-instructions/" + sti + ":skip", "s3", "{\"partyId\":\"C-1001\"}").andExpect(status().isConflict());
        assertThat(jdbc.sql("SELECT count(*) FROM pay_standing_instruction_audit WHERE instruction_id = ?").param(sti).query(Long.class)
                .single()).isEqualTo(3L); // created, run 2 announced, run 3 skipped
    }

    /**
     * What a stop of the bank leaves running (#650): the first payment of a plan is an order made together with the plan, so a switch or
     * a block that comes between the two does not reach it here. The next occurrence asks for a new order and is refused.
     */
    private void theFirstPaymentIsSentAndTheNextRefused(Runnable stop, String code) throws Exception {
        String first = pmt();
        String body = create(first, "SG_INTERNAL_OWN", "2026-12-30", MONTHLY_3).andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString();
        String sti = com.jayway.jsonpath.JsonPath.read(body, "$.schedule.standingInstructionId");
        stop.run();
        create(pmt(), "SG_INTERNAL_OWN", null, null).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value(code));

        NOW.set(day("2026-12-30"));
        assertThat(orders.activateDue(10)).isEqualTo(1);
        assertThat(statusOf(first)).isEqualTo("INITIATED");

        NOW.set(day("2027-02-01"));
        assertThat(instructions.announceDue(10)).isEqualTo(1);
        create(pmt(), "SG_INTERNAL_OWN", "2027-02-01", "{\"standingInstructionId\":\"" + sti + "\",\"occurrence\":2}")
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value(code));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_order").query(Long.class).single()).isEqualTo(1L);
    }

    @Test
    void aSwitchLeavesTheFirstPaymentOfAnEarlierPlanAndStopsTheNext() throws Exception {
        try {
            theFirstPaymentIsSentAndTheNextRefused(() -> jdbc.sql("INSERT INTO pay_kill_switch (tenant_id, payment_type, switch_off, reason, "
                    + "change_id, proposed_by, approved_by, approved_at) VALUES ('bank-a', 'INTERNAL_TRANSFER', true, 'Hub outage', 'ksc_1', "
                    + "'op-maker', 'op-checker', now())").update(), "PAYMENT_TYPE_SUSPENDED");
        } finally {
            jdbc.sql("DELETE FROM pay_kill_switch").update();
        }
    }

    @Test
    void anOperatorBlockLeavesTheFirstPaymentOfAnEarlierPlanAndStopsTheNext() throws Exception {
        try {
            theFirstPaymentIsSentAndTheNextRefused(() -> jdbc.sql("INSERT INTO pay_payment_block (tenant_id, block_id, party_id, payment_type, "
                    + "status, reason, created_by, created_at, expires_at, approved_by, approved_at, version) VALUES ('bank-a', 'blk_1', 'C-1001', "
                    + "'INTERNAL_TRANSFER', 'APPROVED', 'Scam alert', 'op-maker', now(), now() + interval '1 hour', 'op-checker', now(), 2)")
                    .update(), "PAYMENT_BLOCKED");
        } finally {
            jdbc.sql("DELETE FROM pay_payment_block").update();
        }
    }

    @Test
    void aStoppedPlanMakesNoMoreOccurrencesAndTheAuditTrailCannotBeChanged() throws Exception {
        String first = pmt();
        String body = create(first, "SG_INTERNAL_OWN", "2026-12-30", MONTHLY_3).andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString();
        String sti = com.jayway.jsonpath.JsonPath.read(body, "$.schedule.standingInstructionId");

        send("/api/v1/standing-instructions/" + sti + ":stop", "t1", "{\"partyId\":\"C-1001\"}").andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.status").value("STOPPED"));
        send("/api/v1/standing-instructions/" + sti + ":stop", "t2", "{\"partyId\":\"C-1001\"}").andExpect(status().isOk());
        assertThat(events("payments.standing-instruction.stopped.v1")).isEqualTo(1);

        NOW.set(day("2027-03-01"));
        assertThat(instructions.announceDue(10)).isZero();

        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.dao.DataAccessException.class,
                () -> jdbc.sql("UPDATE pay_standing_instruction_audit SET actor = 'x'").update());
    }

    @Test
    void anOccurrenceOrderLinksToItsPlanOnceAndForOneCustomerOnly() throws Exception {
        String first = pmt();
        String body = create(first, "SG_INTERNAL_OWN", "2026-12-30", MONTHLY_3).andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString();
        String sti = com.jayway.jsonpath.JsonPath.read(body, "$.schedule.standingInstructionId");
        String schedule = "{\"standingInstructionId\":\"" + sti + "\",\"occurrence\":2}";

        NOW.set(day("2027-02-01"));
        assertThat(instructions.announceDue(10)).isEqualTo(1); // an order is made only for an occurrence payments announced
        String second = pmt();
        create(second, "SG_INTERNAL_OWN", "2027-02-01", schedule).andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("INITIATED")).andExpect(jsonPath("$.schedule.occurrence").value(2));
        create(pmt(), "SG_INTERNAL_OWN", "2027-02-01", schedule).andExpect(status().isConflict());
        assertThat(jdbc.sql("SELECT count(*) FROM pay_order").query(Long.class).single()).isEqualTo(2L);

        String other = body.isEmpty() ? "" : pmt();
        mvc.perform(post("/api/v2/payment-orders").with(service()).header("Idempotency-Key", "k-other").contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"paymentId":"%s","paymentType":"SG_INTERNAL_OWN","partyId":"C-2002",
                         "debtorAccount":{"accountId":"acc_01JD00000000000000000000A2","name":"Lim Mei Ling"},
                         "amount":{"currency":"SGD","amountMinor":50000},
                         "creditor":{"kind":"ACCOUNT","accountNumber":"100-300001-1"},
                         "uetr":"%s","endToEndId":"E2EOTHER","requestedExecutionDate":"2027-02-01",
                         "schedule":{"standingInstructionId":"%s","occurrence":3}}""".formatted(other, UUID.randomUUID(), sti)))
                .andExpect(status().isNotFound());
    }

    private void startFirst(String date) {
        NOW.set(day(date));
        assertThat(orders.activateDue(10)).isEqualTo(1);
    }

    /** A plan whose first payment has started on its day. */
    private String plan(String firstDate, String recurrence) throws Exception {
        String sti = planFor("SG_INTERNAL_OWN", pmt(), firstDate, recurrence);
        startFirst(firstDate);
        return sti;
    }

    private String planFor(String type, String first, String firstDate, String recurrence) throws Exception {
        return com.jayway.jsonpath.JsonPath.read(create(first, type, firstDate, "{\"recurrence\":" + recurrence + "}")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.schedule.standingInstructionId");
    }

    private static String monthly(int count) {
        return "{\"frequency\":\"MONTHLY\",\"interval\":1,\"count\":" + count + ",\"businessDayRule\":\"FOLLOWING\"}";
    }

    private static String payment(String sti, int number) {
        return "{\"standingInstructionId\":\"" + sti + "\",\"occurrence\":" + number + "}";
    }

    private ResultActions read(String sti, int number) throws Exception {
        return mvc.perform(get("/api/v1/standing-instructions/" + sti).param("partyId", "C-1001").param("occurrence", "" + number).with(service()))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC));
    }

    private boolean holdsReference(String sti) {
        return jdbc.sql("SELECT jsonb_exists(creditor, 'billReferenceEnc') FROM pay_standing_instruction WHERE instruction_id = ?").param(sti)
                .query(Boolean.class).single();
    }

    /** #740: the start of payment 2 failed, and the customer skips payment 3 before it is tried again; with three payments, 3 is the last. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {3, 5})
    void anAnnouncedPaymentIsStillMadeAfterTheCustomerSkippedTheNextOne(int count) throws Exception {
        String sti = plan("2026-12-30", monthly(count));
        jdbc.sql("UPDATE pay_standing_instruction SET creditor = creditor || '{\"billReferenceEnc\":\"sealed\"}' WHERE instruction_id = ?")
                .param(sti).update();
        NOW.set(day("2027-02-01"));
        assertThat(instructions.announceDue(10)).isEqualTo(1);
        send("/api/v1/standing-instructions/" + sti + ":skip", "skip-3", "{\"partyId\":\"C-1001\"}").andExpect(status().isOk());

        assertThat(holdsReference(sti)).as("payment 2 still needs what a bill plan keeps sealed").isTrue();
        read(sti, 2).andExpect(jsonPath("$.lastDue.occurrence").value(2)).andExpect(jsonPath("$.lastDue.executionDate").value("2027-02-01"))
                .andExpect(jsonPath("$.lastDue.payable").value(true));
        read(sti, 3).andExpect(jsonPath("$.lastDue").doesNotExist());
        create(pmt(), "SG_INTERNAL_OWN", "2027-03-01", payment(sti, 3)).andExpect(status().isUnprocessableEntity());
        create(pmt(), "SG_INTERNAL_OWN", "2027-02-01", payment(sti, 2)).andExpect(status().isCreated());
        assertThat(holdsReference(sti)).isEqualTo(count > 3);
    }

    /** A daily plan from Friday 18 December: the payments of Saturday, Sunday and Monday all run on Monday the 21st, each of them once. */
    @Test
    void theThreePaymentsOfADailyPlanThatFallOnOneMondayAreEachMadeOnce() throws Exception {
        String sti = plan("2026-12-18", "{\"frequency\":\"DAILY\",\"interval\":1,\"count\":10,\"businessDayRule\":\"FOLLOWING\"}");
        NOW.set(day("2026-12-21"));
        for (int run = 0; run < 4; run++) {
            instructions.announceDue(10);
        }
        assertThat(events("payments.standing-instruction.occurrence-due.v1")).isEqualTo(3);
        try (var copies = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            for (int n = 2; n <= 4; n++) {
                String schedule = payment(sti, n);
                read(sti, n).andExpect(jsonPath("$.lastDue.executionDate").value("2026-12-21")).andExpect(jsonPath("$.lastDue.payable").value(true));
                java.util.concurrent.Callable<Integer> one = () -> create(pmt(), "SG_INTERNAL_OWN", "2026-12-21", schedule).andReturn()
                        .getResponse().getStatus();
                var both = copies.invokeAll(java.util.List.of(one, one));
                assertThat(java.util.List.of(both.get(0).get(), both.get(1).get())).containsExactlyInAnyOrder(201, 409);
            }
        }
        assertThat(jdbc.sql("SELECT count(*) FROM pay_order").query(Long.class).single()).isEqualTo(4L);
    }

    @Test
    void aPaymentReportedAsMissedOrPastTheCatchUpDaysIsNotMadeAndTheCustomerIsToldOnce() throws Exception {
        String sti = plan("2026-12-30", monthly(5));
        NOW.set(day("2027-02-01"));
        assertThat(instructions.announceDue(10)).isEqualTo(1);
        NOW.set(day("2027-02-05"));
        create(pmt(), "SG_INTERNAL_OWN", "2027-02-01", payment(sti, 2)).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("OCCURRENCE_MISMATCH"));
        NOW.set(day("2027-02-02"));
        String miss = "/api/v1/standing-instructions/" + sti + "/occurrences/2:miss";
        send(miss, "r1", "{\"partyId\":\"C-1001\",\"reason\":\"ACCOUNT_NOT_OWNED\"}").andExpect(status().isOk());
        send(miss, "r2", "{\"partyId\":\"C-1001\",\"reason\":\"START_PAST_CATCH_UP\"}").andExpect(status().isOk());
        assertThat(events("payments.standing-instruction.occurrence-missed.v1")).isEqualTo(1);
        read(sti, 2).andExpect(jsonPath("$.lastDue.payable").value(false));
        create(pmt(), "SG_INTERNAL_OWN", "2027-02-01", payment(sti, 2)).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("OCCURRENCE_REPORTED_MISSED"));
    }

    /** The customer's change is made but not yet committed when the order for the second payment arrives: the order waits, then sees it. */
    private void theOrderSees(java.util.function.Consumer<String> change, String code) throws Exception {
        String sti = plan("2026-12-30", monthly(3));
        NOW.set(day("2027-02-01"));
        assertThat(instructions.announceDue(10)).isEqualTo(1);
        String second = pmt();
        try (var pool = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var answer = tx.execute(s -> {
                change.accept(sti);
                var waiting = pool.submit(() -> create(second, "SG_INTERNAL_OWN", "2027-02-01", payment(sti, 2)).andReturn().getResponse());
                org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(20)).until(() -> waiting.isDone()
                        || jdbc.sql("SELECT count(*) FROM pg_locks WHERE NOT granted").query(Integer.class).single() > 0);
                assertThat(waiting.isDone()).as("the order was answered before the change was committed").isFalse();
                return waiting;
            }).get(20, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(answer.getStatus()).isEqualTo(422);
            assertThat(answer.getContentAsString()).contains(code);
        }
        assertThat(jdbc.sql("SELECT count(*) FROM pay_order WHERE payment_id = ?").param(second).query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM pay_standing_instruction_order WHERE occurrence = 2").query(Integer.class).single()).isZero();
    }

    @Test
    void aPlanStoppedWhileItsNextPaymentIsMadeMakesNoPayment() throws Exception {
        theOrderSees(sti -> instructions.stop("bank-a", sti, "C-1001", "c-stop"), "STANDING_INSTRUCTION_STOPPED");
    }

    /** The customer is told that nothing was sent, on one connection, while the order for the same date arrives on another. */
    @Test
    void aPaymentReportedAsMissedWhileItsOrderArrivesIsNotMade() throws Exception {
        theOrderSees(sti -> instructions.missed("bank-a", sti, "C-1001", 2, "ACCOUNT_NOT_OWNED", "c-miss"), "OCCURRENCE_REPORTED_MISSED");
        assertThat(events("payments.standing-instruction.occurrence-missed.v1")).isEqualTo(1);
    }

    /** The other way round: the order is stored but not yet committed when the report arrives. The payment is made, the customer hears nothing. */
    @Test
    void aReportThatArrivesWhileTheOrderIsMadeIsRefused() throws Exception {
        String sti = plan("2026-12-30", monthly(3));
        NOW.set(day("2027-02-01"));
        assertThat(instructions.announceDue(10)).isEqualTo(1);
        try (var pool = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var report = tx.execute(s -> {
                try {
                    create(pmt(), "SG_INTERNAL_OWN", "2027-02-01", payment(sti, 2)).andExpect(status().isCreated());
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                var waiting = pool.submit(() -> send("/api/v1/standing-instructions/" + sti + "/occurrences/2:miss", "late-report",
                        "{\"partyId\":\"C-1001\",\"reason\":\"ACCOUNT_NOT_OWNED\"}").andReturn().getResponse());
                org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(20)).until(() -> waiting.isDone()
                        || jdbc.sql("SELECT count(*) FROM pg_locks WHERE NOT granted").query(Integer.class).single() > 0);
                assertThat(waiting.isDone()).as("the report was answered before the order was committed").isFalse();
                return waiting;
            }).get(20, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(report.getStatus()).isEqualTo(409);
        }
        assertThat(events("payments.standing-instruction.occurrence-missed.v1")).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM pay_standing_instruction_order WHERE occurrence = 2").query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void anAmountLoweredWhileThePaymentIsMadeIsNotPaidWithTheOldAmount() throws Exception {
        theOrderSees(sti -> instructions.changeAmount("bank-a", sti, "C-1001", com.horus.bap.commons.money.Money.ofMinor("SGD", 40_000), null,
                "k-lower", "c-lower"), "OCCURRENCE_MISMATCH");
    }

    @Test
    void anOutageShorterThanTheCatchUpWindowRunsTheOccurrenceLateAndALongerOneMarksItMissedWithAnEvent() throws Exception {
        String first = pmt();
        String body = create(first, "SG_INTERNAL_OWN", "2026-12-30", MONTHLY_3).andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString();
        String sti = com.jayway.jsonpath.JsonPath.read(body, "$.schedule.standingInstructionId");

        startFirst("2026-12-30");

        // Run 2 is due on Monday 1 Feb 2027. The service was down for two days (catch-up window is three): it still runs, flagged late.
        NOW.set(day("2027-02-03"));
        assertThat(instructions.announceDue(10)).isEqualTo(1);
        String payload = jdbc.sql("SELECT payload::text FROM pay_outbox WHERE event_type = 'payments.standing-instruction.occurrence-due.v1'")
                .query(String.class).single();
        assertThat(payload).contains("\"occurrence\": 2").contains("\"late\": true");
        assertThat(events("payments.standing-instruction.occurrence-missed.v1")).isZero();
        assertThat(alerts()).isEmpty();

        // Run 3 is due on Monday 1 Mar. The outage lasts nine days: past the window, the occurrence is not paid and the customer is told.
        NOW.set(day("2027-03-10"));
        assertThat(instructions.announceDue(10)).isZero();
        assertThat(events("payments.standing-instruction.occurrence-missed.v1")).isEqualTo(1);
        String missed = jdbc.sql("SELECT payload::text FROM pay_outbox WHERE event_type = 'payments.standing-instruction.occurrence-missed.v1'")
                .query(String.class).single();
        assertThat(missed).contains("\"occurrence\": 3").contains("OUTAGE_PAST_CATCH_UP").contains("MANDATORY").doesNotContain("100-300001-1");
        assertThat(alerts()).singleElement().asString().startsWith("PLAN_PAYMENT_MISSED: S$500.00")
                .endsWith(" was due on 1 Mar 2027. Nothing was sent. If you still want to pay it, make the payment yourself. "
                        + "No more payments are left in this plan.").doesNotContain("100-300001-1");
        mvc.perform(get("/api/v1/payment-alerts").with(bff()).header("X-Customer-Id", "C-1001")).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.data[0].topic").value("PLAN_PAYMENT_MISSED"))
                .andExpect(jsonPath("$.data[0].kind").value("PAYMENT_RETURNED")) // for an app that does not read the topic
                .andExpect(jsonPath("$.data[0].title").value("We did not make a repeating payment"))
                .andExpect(jsonPath("$.data[0].paymentId").doesNotExist());
        mvc.perform(get("/api/v1/standing-instructions/" + sti).param("partyId", "C-1001").with(service()))
                .andExpect(jsonPath("$.status").value("COMPLETED"));
    }

    /** #732: run 2 falls on Saturday 30 Jan and moves to Monday 1 Feb. The plan names that date, so the start can ask for it. */
    @Test
    void thePlanNamesTheDateOfThePaymentAnnouncedLastAndWhetherItCanStillBePaid() throws Exception {
        String body = create(pmt(), "SG_INTERNAL_OWN", "2026-12-30", MONTHLY_3).andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString();
        String sti = com.jayway.jsonpath.JsonPath.read(body, "$.schedule.standingInstructionId");
        String plan = "/api/v1/standing-instructions/" + sti;
        mvc.perform(get(plan).param("partyId", "C-1001").with(service())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.lastDue").doesNotExist());

        NOW.set(day("2027-02-01"));
        assertThat(instructions.announceDue(10)).isEqualTo(1);
        mvc.perform(get(plan).param("partyId", "C-1001").with(service())).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.lastDue.occurrence").value(2)).andExpect(jsonPath("$.lastDue.executionDate").value("2027-02-01"))
                .andExpect(jsonPath("$.lastDue.payable").value(true));
        NOW.set(day("2027-02-04")); // three days late: the last day it is paid
        mvc.perform(get(plan).param("partyId", "C-1001").with(service())).andExpect(jsonPath("$.lastDue.payable").value(true));
        NOW.set(day("2027-02-05"));
        mvc.perform(get(plan).param("partyId", "C-1001").with(service())).andExpect(jsonPath("$.lastDue.payable").value(false));
    }

    @Test
    void theProcessLayerReportsAnAnnouncedOccurrenceItCouldNotStartOnceAndTheCustomerIsToldOnce() throws Exception {
        String body = create(pmt(), "SG_INTERNAL_OWN", "2026-12-30", MONTHLY_3).andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString();
        String sti = com.jayway.jsonpath.JsonPath.read(body, "$.schedule.standingInstructionId");
        String miss = "/api/v1/standing-instructions/" + sti + "/occurrences/2:miss";

        send(miss, "m0", "{\"partyId\":\"C-1001\",\"reason\":\"PLAN_STOPPED\"}").andExpect(status().isConflict()); // not announced yet
        NOW.set(day("2027-02-01"));
        assertThat(instructions.announceDue(10)).isEqualTo(1);
        send(miss, "m1", "{\"partyId\":\"C-2002\",\"reason\":\"PLAN_STOPPED\"}").andExpect(status().isNotFound());
        send(miss, "m2", "{\"partyId\":\"C-1001\",\"reason\":\"PLAN_STOPPED\"}").andExpect(status().isOk()).andExpect(openApi().isValid(SPEC));
        send(miss, "m3", "{\"partyId\":\"C-1001\",\"reason\":\"PLAN_STOPPED\"}").andExpect(status().isOk());
        assertThat(events("payments.standing-instruction.occurrence-missed.v1")).isEqualTo(1);
        // The process may give up on the same payment later for another reason: the customer still hears of it once.
        send(miss, "m4", "{\"partyId\":\"C-1001\",\"reason\":\"START_PAST_CATCH_UP\"}").andExpect(status().isOk());
        assertThat(alerts()).singleElement().asString().startsWith("PLAN_PAYMENT_MISSED: ").contains("1 Feb 2027").doesNotContain("No more payments");
    }

    @Test
    void aPlanPaymentThatDoesNotGoThroughOnItsDayIsToldOnceWithoutTheReason() throws Exception {
        String sti = planOf(pmt());
        NOW.set(day("2027-02-01"));
        assertThat(instructions.announceDue(10)).isEqualTo(1);
        String second = pmt();
        create(second, "SG_INTERNAL_OWN", "2027-02-01", "{\"standingInstructionId\":\"" + sti + "\",\"occurrence\":2}")
                .andExpect(status().isCreated());
        assertThat(alerts()).isEmpty();
        String reject = "{\"reasonCode\":\"LIMIT_EXCEEDED\",\"reasonMessage\":\"Daily limit reached\"}";
        send("/api/v2/payment-orders/" + second + ":reject", "r1", reject).andExpect(status().isOk());
        send("/api/v2/payment-orders/" + second + ":reject", "r1", reject).andExpect(status().isOk());

        assertThat(alerts()).singleElement().asString().startsWith("PLAN_PAYMENT_FAILED: S$500.00")
                .contains("was due on 1 Feb 2027. Nothing was sent.").doesNotContainIgnoringCase("limit");
        assertThat(jdbc.sql("SELECT payment_id FROM pay_alert").query(String.class).single()).isEqualTo(second);
        assertThat(jdbc.sql("SELECT reason_code FROM pay_alert").query(String.class).optional()).isEmpty();
    }

    @Test
    void aFailedPlanPaymentIsToldWithItsOwnAmountAlsoWhenThePlanWasRaisedMeanwhile() throws Exception {
        String first = pmt();
        String sti = planOf(first); // S$500.00
        startFirst("2026-12-30"); // from here on a raise is for the payments after it
        when(stepUp.consume(eq("bank-a"), eq("C-1001"), anyString(), eq("tok-9"), eq("STANDING_INSTRUCTION_AMOUNT_RAISE"), anyMap()))
                .thenReturn(new CustomerStepUp.Consumed("chl-9", "OTP", Instant.now()));
        change(sti, "C-1001", "w1", "SGD", 70_000, "tok-9").andExpect(status().isOk());
        long own = jdbc.sql("SELECT amount_minor FROM pay_order WHERE payment_id = ?").param(first).query(Long.class).single();
        send("/api/v2/payment-orders/" + first + ":reject", "w2", "{\"reasonCode\":\"LIMIT_EXCEEDED\",\"reasonMessage\":\"Daily limit reached\"}")
                .andExpect(status().isOk());

        assertThat(own).isEqualTo(50_000);
        assertThat(alerts()).singleElement().asString().startsWith("PLAN_PAYMENT_FAILED: S$500.00").contains("30 Dec 2026");
        assertThat(jdbc.sql("SELECT amount_minor FROM pay_alert").query(Long.class).single()).isEqualTo(50_000);
    }

    @Test
    void aCancelASkipAndAStopAreEachToldOnceAndNothingElseIsToldAboutThem() throws Exception {
        String first = pmt();
        String sti = planOf(first);
        send("/api/v2/payment-orders/" + first + ":cancel", "a1", "{\"partyId\":\"C-1001\"}").andExpect(status().isOk());
        send("/api/v1/standing-instructions/" + sti + ":skip", "a2", "{\"partyId\":\"C-1001\"}").andExpect(status().isOk());
        send("/api/v1/standing-instructions/" + sti + ":stop", "a3", "{\"partyId\":\"C-1001\"}").andExpect(status().isOk());
        send("/api/v2/payment-orders/" + first + ":cancel", "a4", "{\"partyId\":\"C-1001\"}").andExpect(status().isOk());
        send("/api/v1/standing-instructions/" + sti + ":stop", "a5", "{\"partyId\":\"C-1001\"}").andExpect(status().isOk());
        assertThat(alerts()).hasSize(3).anySatisfy(a -> assertThat(a).startsWith("SCHEDULED_PAYMENT_CANCELLED: S$500.00"))
                .anySatisfy(a -> assertThat(a).startsWith("PLAN_PAYMENT_SKIPPED: S$500.00").contains("1 Feb 2027"))
                .anySatisfy(a -> assertThat(a).startsWith("PLAN_STOPPED: S$500.00"));
        mvc.perform(get("/api/v1/payment-alerts").with(bff()).header("X-Customer-Id", "C-1001")).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.data.length()").value(3));
    }

    /** The first payment ends with the plan, or alone when it is skipped (#740); the customer asked for one thing and is told one thing. */
    @Test
    void aStopOrASkipThatAlsoEndsTheFirstPaymentIsToldOnce() throws Exception {
        String stopped = planOf(pmt());
        act(stopped, "stop", "b1", "").andExpect(status().isOk()).andExpect(jsonPath("$.cancelledOccurrence").value(1));
        assertThat(alerts()).singleElement().asString().startsWith("PLAN_STOPPED: ");

        String skipped = planOf(pmt());
        act(skipped, "skip", "b2", ",\"occurrence\":1").andExpect(status().isOk()).andExpect(jsonPath("$.cancelledOccurrence").value(1));
        act(skipped, "skip", "b3", ",\"occurrence\":1").andExpect(status().isOk());
        assertThat(alerts()).hasSize(2).anySatisfy(a -> assertThat(a).startsWith("PLAN_PAYMENT_SKIPPED: ").contains("30 Dec 2026"));
    }

    @Test
    void anOccurrenceOrderThatDiffersFromItsPlanInAmountDebitAccountOrCreditorIsRefusedNeutrally() throws Exception {
        String body = create(pmt(), "SG_INTERNAL_OWN", "2026-12-30", MONTHLY_3).andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString();
        String sti = com.jayway.jsonpath.JsonPath.read(body, "$.schedule.standingInstructionId");
        NOW.set(day("2027-02-01"));
        assertThat(instructions.announceDue(10)).isEqualTo(1);
        String schedule = "{\"standingInstructionId\":\"" + sti + "\",\"occurrence\":2}";
        String[][] variants = {
                {"\"amountMinor\":50000", "\"amountMinor\":5000000"},
                {"acc_01JD00000000000000000000A1", "acc_01JD00000000000000000000A9"},
                {"100-300001-1", "100-999999-9"}};
        for (String[] v : variants) {
            String paymentId = pmt();
            String payload = """
                    {"paymentId":"%s","paymentType":"SG_INTERNAL_OWN","partyId":"C-1001",
                     "debtorAccount":{"accountId":"acc_01JD00000000000000000000A1","name":"Tan Wei Ming"},
                     "amount":{"currency":"SGD","amountMinor":50000},
                     "creditor":{"kind":"ACCOUNT","accountNumber":"100-300001-1"},
                     "uetr":"%s","endToEndId":"E2E%s","requestedExecutionDate":"2027-02-01","schedule":%s}"""
                    .formatted(paymentId, UUID.randomUUID(), paymentId.substring(4, 20), schedule).replace(v[0], v[1]);
            mvc.perform(post("/api/v2/payment-orders").with(service()).header("Idempotency-Key", "k-" + paymentId)
                            .contentType(MediaType.APPLICATION_JSON).content(payload))
                    .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("OCCURRENCE_MISMATCH"));
        }
        // None of the refusals left an order behind: the occurrence is still free for the right payment.
        assertThat(jdbc.sql("SELECT count(*) FROM pay_order").query(Long.class).single()).isEqualTo(1L);
        create(pmt(), "SG_INTERNAL_OWN", "2027-02-01", schedule).andExpect(status().isCreated());
    }

    @Test
    void twoCancelsAtTheSameTimeMakeOneTransitionAndOneEventAndACancelRacingTheStartNeverCancelsARoutedOrder() throws Exception {
        String id = pmt();
        create(id, "SG_INTERNAL_OWN", "2026-12-23", null).andExpect(status().isCreated());
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        var go = new java.util.concurrent.CountDownLatch(1);
        java.util.List<java.util.concurrent.Future<Integer>> results = new java.util.ArrayList<>();
        for (int n = 0; n < 2; n++) {
            String key = "race-" + n;
            results.add(pool.submit(() -> {
                go.await();
                return send("/api/v2/payment-orders/" + id + ":cancel", key, "{\"partyId\":\"C-1001\"}").andReturn().getResponse().getStatus();
            }));
        }
        go.countDown();
        for (var r : results) {
            assertThat(r.get()).isEqualTo(200);
        }
        pool.shutdown();
        assertThat(statusOf(id)).isEqualTo("REJECTED");
        assertThat(events("payments.order.cancelled.v2")).isEqualTo(1);

        // A routed order cannot be cancelled: the transition is conditional on the state, so the cancel loses the race to the start.
        String routed = pmt();
        create(routed, "SG_INTERNAL_OWN", "2026-12-23", null).andExpect(status().isCreated());
        NOW.set(day("2026-12-23"));
        assertThat(orders.activateDue(10)).isEqualTo(1);
        jdbc.sql("UPDATE pay_order SET status = 'ROUTED' WHERE payment_id = ?").param(routed).update();
        send("/api/v2/payment-orders/" + routed + ":cancel", "late", "{\"partyId\":\"C-1001\"}").andExpect(status().isConflict());
        assertThat(statusOf(routed)).isEqualTo("ROUTED");
    }

    // ---- D-122: the customer confirms once, when the payment or the plan is made ----------------------------------------

    private ResultActions order(String paymentId, String action, String body) throws Exception {
        return send("/api/v2/payment-orders/" + paymentId + ":" + action, action + "-" + paymentId, body);
    }

    private void iamAccepts(String reference) {
        when(stepUp.consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap()))
                .thenReturn(new CustomerStepUp.Consumed(reference, "PASSKEY", Instant.parse("2026-12-16T02:01:00Z")));
    }

    private String referenceOf(String paymentId) {
        return jdbc.sql("SELECT authorisation_ref FROM pay_order WHERE payment_id = ?").param(paymentId)
                .query((rs, n) -> java.util.Optional.ofNullable(rs.getString(1))).single().orElse(null);
    }

    @Test
    void aPaymentForALaterDateIsConfirmedWhenItIsMadeAndKeepsTheSignatureOnItsDay() throws Exception {
        String p = pmt();
        create(p, "SG_INTERNAL_OWN", "2026-12-30", null).andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("SCHEDULED"));
        order(p, "request-authorisation", "").andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("PENDING_AUTH"));
        NOW.set(day("2026-12-30"));
        assertThat(orders.activateDue(10)).isZero(); // not confirmed: it does not start, even on its day
        NOW.set(day("2026-12-16"));

        iamAccepts("chl-made");
        order(p, "sign", "{\"stepUpToken\":\"tok-1\"}").andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("SCHEDULED"));
        assertThat(orders.activateDue(10)).isZero();

        NOW.set(day("2026-12-30"));
        assertThat(orders.activateDue(10)).isEqualTo(1);
        assertThat(statusOf(p)).isEqualTo("INITIATED"); // every check of the day still runs
        assertThat(referenceOf(p)).isEqualTo("chl-made");
    }

    /** Asked at 23:59, confirmed at 00:01: the order must not skip the checks of its day. */
    @Test
    void aConfirmationThatArrivesAfterMidnightStillLeavesTheOrderToStartWithAllChecks() throws Exception {
        String p = pmt();
        create(p, "SG_INTERNAL_OWN", "2026-12-17", null).andExpect(status().isCreated());
        NOW.set(Instant.parse("2026-12-16T15:59:00Z"));
        order(p, "request-authorisation", "").andExpect(status().isOk());
        NOW.set(Instant.parse("2026-12-16T16:01:00Z"));
        iamAccepts("chl-midnight");
        order(p, "sign", "{\"stepUpToken\":\"tok-1\"}").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SCHEDULED"));
        assertThat(orders.activateDue(10)).isEqualTo(1);
        assertThat(statusOf(p)).isEqualTo("INITIATED");
    }

    @Test
    void onItsDayAScheduledOrderIsNotAskedBeforeItIsChecked() throws Exception {
        String p = pmt();
        create(p, "SG_INTERNAL_OWN", "2026-12-17", null).andExpect(status().isCreated());
        NOW.set(day("2026-12-17"));
        order(p, "request-authorisation", "").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PAYMENT_STATE_CONFLICT"));
        assertThat(statusOf(p)).isEqualTo("SCHEDULED");
    }

    @Test
    void aLaterPaymentOfAPlanCarriesTheApprovalGivenForThePlan() throws Exception {
        String first = pmt();
        String sti = planOf(first);
        order(first, "request-authorisation", "").andExpect(status().isOk());
        iamAccepts("chl-plan");
        order(first, "sign", "{\"stepUpToken\":\"tok-1\"}").andExpect(status().isOk());

        NOW.set(day("2027-02-01"));
        assertThat(instructions.announceDue(10)).isEqualTo(1);
        mvc.perform(get("/api/v1/standing-instructions/" + sti).param("partyId", "C-1001").with(service())).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.lastDue.approvalMissing").value(false));
        String second = pmt();
        create(second, "SG_INTERNAL_OWN", "2027-02-01", "{\"standingInstructionId\":\"" + sti + "\",\"occurrence\":2}")
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC));
        assertThat(referenceOf(second)).isEqualTo("chl-plan");
    }

    @Test
    void aPlanWhoseFirstPaymentWasNeverConfirmedMakesNoLaterPayment() throws Exception {
        String first = pmt();
        String sti = planOf(first);
        order(first, "request-authorisation", "").andExpect(status().isOk());

        NOW.set(day("2027-02-01"));
        assertThat(instructions.announceDue(10)).isEqualTo(1);
        mvc.perform(get("/api/v1/standing-instructions/" + sti).param("partyId", "C-1001").with(service())).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.lastDue.approvalMissing").value(true));
        create(pmt(), "SG_INTERNAL_OWN", "2027-02-01", "{\"standingInstructionId\":\"" + sti + "\",\"occurrence\":2}")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("APPROVAL_MISSING"));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_order").query(Long.class).single()).isEqualTo(1L);
    }

    // ---- #762: the payee is another customer's account that is not saved -------------------------------------------------

    @Test
    void aPlanToAPayeeThatIsNotSavedMakesNoLaterPaymentWithoutAnApproval() throws Exception {
        accountBelongsTo("C-2002");
        String sti = planOf(pmt()); // never asked and never confirmed
        NOW.set(day("2027-02-01"));
        assertThat(instructions.announceDue(10)).isEqualTo(1);
        read(sti, 2).andExpect(jsonPath("$.lastDue.approvalMissing").value(true));
        create(pmt(), "SG_INTERNAL_OWN", "2027-02-01", payment(sti, 2)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("APPROVAL_MISSING"));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_order").query(Long.class).single()).isEqualTo(1L);
    }

    @Test
    void aPlanToAPayeeThatIsNotSavedIsConfirmedOnceAndItsPaymentsAreAuthorisedWithoutAnother() throws Exception {
        accountBelongsTo("C-2002");
        String first = pmt();
        String sti = planOf(first);
        order(first, "request-authorisation", "").andExpect(status().isOk());
        iamAccepts("chl-plan");
        order(first, "sign", "{\"stepUpToken\":\"tok-1\"}").andExpect(status().isOk());
        startFirst("2026-12-30");
        authorisedUnasked(first);

        NOW.set(day("2027-02-01"));
        assertThat(instructions.announceDue(10)).isEqualTo(1);
        String second = pmt();
        create(second, "SG_INTERNAL_OWN", "2027-02-01", payment(sti, 2)).andExpect(status().isCreated());
        authorisedUnasked(second);
        verify(stepUp, org.mockito.Mockito.times(1)).consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap());
    }

    /** On the day the order is checked and authorised with the approval it already has. */
    private void authorisedUnasked(String paymentId) throws Exception {
        order(paymentId, "validate", "{\"payeeNameMasked\":\"R** N***\"}").andExpect(status().isOk());
        order(paymentId, "authorise", "{\"limitReservationId\":\"lim_" + paymentId.substring(4) + "\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AUTHORISED"));
    }

    @Test
    void aFirstPaymentNotConfirmedInTimeStopsThePlanAndTheCustomerIsTold() throws Exception {
        String first = pmt();
        String sti = planOf(first);
        order(first, "request-authorisation", "").andExpect(status().isOk());
        order(first, "expire", "").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("EXPIRED"));

        assertThat(jdbc.sql("SELECT status FROM pay_standing_instruction WHERE instruction_id = ?").param(sti).query(String.class).single())
                .isEqualTo("STOPPED");
        assertThat(audits(sti, "STOPPED")).isEqualTo(1);
        assertThat(jdbc.sql("SELECT payload::text FROM pay_outbox WHERE event_type = 'payments.standing-instruction.stopped.v1'")
                .query(String.class).single()).contains("NOT_CONFIRMED").contains("\"customerAlert\": \"MANDATORY\"");
        assertThat(alerts()).singleElement().asString().startsWith("PLAN_NOT_SET_UP: S$500.00").contains("was not confirmed. Nothing was sent.");
        NOW.set(day("2027-02-01"));
        assertThat(instructions.announceDue(10)).isZero();
    }

    /** Its day has come, it was checked, and it waits for the customer's code. */
    private String unconfirmedOnItsDay(String first) throws Exception {
        String sti = planOf(first);
        startFirst("2026-12-30");
        order(first, "validate", "{}").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("VALIDATED"));
        order(first, "request-authorisation", "").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING_AUTH"));
        return sti;
    }

    /** Asked for at 23:59, so it still counts as waiting for its day after midnight: no check of the day was made. */
    private String askedJustBeforeItsDay(String first) throws Exception {
        String sti = planOf(first);
        NOW.set(Instant.parse("2026-12-29T15:59:00Z"));
        order(first, "request-authorisation", "").andExpect(status().isOk());
        NOW.set(Instant.parse("2026-12-29T16:01:00Z"));
        return sti;
    }

    @Test
    void aFirstPaymentAskedForJustBeforeItsDayEndsWithTheStop() throws Exception {
        String first = pmt();
        String sti = askedJustBeforeItsDay(first);
        act(sti, "stop", "n5", "").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("STOPPED"))
                .andExpect(jsonPath("$.cancelledOccurrence").value(1));
        assertThat(statusOf(first)).isEqualTo("EXPIRED");
        assertThat(alerts()).singleElement().asString().startsWith("PLAN_STOPPED: ");
    }

    @Test
    void aFirstPaymentAskedForJustBeforeItsDayCannotBeSkippedAndIsToldWhenItRunsOut() throws Exception {
        String first = pmt();
        String sti = askedJustBeforeItsDay(first);
        act(sti, "skip", "n6", ",\"occurrence\":1").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STANDING_INSTRUCTION_STATE_CONFLICT"));
        runsOut(first);
        assertThat(alerts()).singleElement().asString().startsWith("PLAN_PAYMENT_FAILED: ").contains("This repeating payment was not set up.");
    }

    private void runsOut(String first) throws Exception {
        order(first, "expire", "").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("EXPIRED"));
    }

    /** #740: the customer stopped it, so nothing tells them that it could not be sent. */
    @Test
    void aFirstPaymentStoppedOnItsDayBeforeItWasConfirmedTellsTheStopOnlyWhenItRunsOut() throws Exception {
        String first = pmt();
        String sti = unconfirmedOnItsDay(first);
        act(sti, "stop", "n1", "").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("STOPPED"));
        runsOut(first);
        assertThat(alerts()).singleElement().asString().startsWith("PLAN_STOPPED: ");
    }

    @Test
    void aFirstPaymentSkippedOnItsDayBeforeItWasConfirmedSaysThePlanWasNotSetUpWhenItRunsOut() throws Exception {
        String first = pmt();
        String sti = unconfirmedOnItsDay(first);
        for (String key : new String[] {"n2", "n3"}) { // asked twice, noted once; the payment after it is not touched
            act(sti, "skip", key, ",\"occurrence\":1").andExpect(status().isOk()).andExpect(jsonPath("$.nextOccurrence").value(2))
                    .andExpect(jsonPath("$.cancelledOccurrence").doesNotExist());
        }
        assertThat(audits(sti, "SKIP_ASKED_AFTER_START")).isEqualTo(1);
        assertThat(alerts()).isEmpty();
        runsOut(first);
        assertThat(alerts()).singleElement().asString().startsWith("PLAN_NOT_SET_UP: S$500.00").contains("was not confirmed. Nothing was sent.");
    }

    @Test
    void aFirstPaymentThatRunsOutOnItsDayWithoutTheCustomerDoingAnythingIsTold() throws Exception {
        String first = pmt();
        unconfirmedOnItsDay(first);
        runsOut(first);
        assertThat(alerts()).singleElement().asString().startsWith("PLAN_PAYMENT_FAILED: S$500.00").contains("30 Dec 2026")
                .contains("This repeating payment was not set up. No later payments will be sent.");
    }

    @Test
    void aFirstPaymentRefusedOnItsDayForANewDeviceSaysThatThePlanWasNotSetUp() throws Exception {
        String first = pmt();
        String sti = planOf(first);
        startFirst("2026-12-30");
        order(first, "reject", "{\"reasonCode\":\"COOLING_OFF_ACTIVE\",\"reasonMessage\":\"Not open yet.\"}").andExpect(status().isOk());
        assertThat(audits(sti, "STOPPED")).isEqualTo(1);
        assertThat(alerts()).singleElement().asString().startsWith("PLAN_PAYMENT_FAILED: ")
                .contains("This repeating payment was not set up. No later payments will be sent.");
    }

    /** Skipping a first payment that was confirmed and has started changes nothing, so a failure of it is still told. */
    @Test
    void aStartedFirstPaymentTheCustomerTriedToSkipIsStillToldWhenItFails() throws Exception {
        String first = pmt();
        String sti = planOf(first);
        startFirst("2026-12-30");
        act(sti, "skip", "n4", ",\"occurrence\":1").andExpect(status().isOk());
        assertThat(audits(sti, "SKIP_ASKED_AFTER_START")).isZero();
        order(first, "reject", "{\"reasonCode\":\"LIMIT_EXCEEDED\",\"reasonMessage\":\"Daily limit reached\"}").andExpect(status().isOk());
        assertThat(alerts()).singleElement().asString().startsWith("PLAN_PAYMENT_FAILED: ");
    }

    @Test
    void aFirstPaymentRefusedForANewDeviceStopsThePlan() throws Exception {
        String first = pmt();
        String sti = planOf(first);
        order(first, "reject", "{\"reasonCode\":\"COOLING_OFF_ACTIVE\",\"reasonMessage\":\"Not open yet.\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"));

        assertThat(audits(sti, "STOPPED")).isEqualTo(1);
        assertThat(jdbc.sql("SELECT payload::text FROM pay_outbox WHERE event_type = 'payments.standing-instruction.stopped.v1'")
                .query(String.class).single()).contains("NOT_CONFIRMED").contains("\"customerAlert\": \"MANDATORY\"");
        assertThat(alerts()).singleElement().asString().startsWith("PLAN_NOT_SET_UP: S$500.00").contains("was not confirmed. Nothing was sent.");
        NOW.set(day("2027-02-01"));
        assertThat(instructions.announceDue(10)).isZero();
    }

    // ---- D-122: change the amount of a plan ---------------------------------------------------------------------------

    private String planOf(String first) throws Exception {
        String body = create(first, "SG_INTERNAL_OWN", "2026-12-30", MONTHLY_3).andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString();
        return com.jayway.jsonpath.JsonPath.read(body, "$.schedule.standingInstructionId");
    }

    private ResultActions change(String sti, String party, String key, String currency, long minor, String token) throws Exception {
        String body = "{\"partyId\":\"" + party + "\",\"amount\":{\"currency\":\"" + currency + "\",\"amountMinor\":" + minor + "}"
                + (token == null ? "" : ",\"stepUpToken\":\"" + token + "\"") + "}";
        return send("/api/v1/standing-instructions/" + sti + ":change-amount", key, body);
    }

    private long amountOf(String sti) {
        return jdbc.sql("SELECT amount_minor FROM pay_standing_instruction WHERE instruction_id = ?").param(sti).query(Long.class).single();
    }

    private int audits(String sti, String action) {
        return jdbc.sql("SELECT count(*) FROM pay_standing_instruction_audit WHERE instruction_id = ? AND action = ?").param(sti).param(action)
                .query(Integer.class).single();
    }

    @Test
    void aLowerAmountNeedsNoStepUpAndIsAuditedAndTheCustomerIsToldWithTheOldAmount() throws Exception {
        String sti = planOf(pmt());
        change(sti, "C-1001", "c1", "SGD", 40_000, null).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.amount.amountMinor").value(40_000));
        verify(stepUp, never()).consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap());
        assertThat(amountOf(sti)).isEqualTo(40_000);
        assertThat(audits(sti, "AMOUNT_LOWERED")).isEqualTo(1);
        String payload = jdbc.sql("SELECT payload::text FROM pay_outbox WHERE event_type = 'payments.standing-instruction.amount-changed.v1'")
                .query(String.class).single();
        assertThat(payload).contains("\"previousAmountMinor\": 50000").contains("\"customerAlert\": \"MANDATORY\"").doesNotContain("100-300001-1");
        // the same key again answers the first result and changes nothing more
        change(sti, "C-1001", "c1", "SGD", 40_000, null).andExpect(status().isOk());
        assertThat(audits(sti, "AMOUNT_LOWERED")).isEqualTo(1);
        // the same amount under a new key is no change, no event
        change(sti, "C-1001", "c2", "SGD", 40_000, null).andExpect(status().isOk());
        assertThat(events("payments.standing-instruction.amount-changed.v1")).isEqualTo(1);
    }

    @Test
    void aRaiseNeedsTheCustomersStepUpBoundToThePlanAndTheNewAmountAndTheTokenWorksOnce() throws Exception {
        String sti = planOf(pmt());
        change(sti, "C-1001", "r1", "SGD", 70_000, null).andExpect(status().isUnprocessableContent()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("STEP_UP_REQUIRED"));
        assertThat(amountOf(sti)).isEqualTo(50_000);

        when(stepUp.consume(eq("bank-a"), eq("C-1001"), anyString(), eq("tok-1"), eq("STANDING_INSTRUCTION_AMOUNT_RAISE"), anyMap()))
                .thenReturn(new CustomerStepUp.Consumed("chl-1", "OTP", Instant.now()));
        change(sti, "C-1001", "r2", "SGD", 70_000, "tok-1").andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.amount.amountMinor").value(70_000));
        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<java.util.Map<String, String>> binding = org.mockito.ArgumentCaptor.forClass(java.util.Map.class);
        verify(stepUp).consume(eq("bank-a"), eq("C-1001"), anyString(), eq("tok-1"), eq("STANDING_INSTRUCTION_AMOUNT_RAISE"), binding.capture());
        assertThat(binding.getValue()).containsEntry("instructionId", sti).containsEntry("currency", "SGD").containsEntry("amountMinor", "70000");
        assertThat(audits(sti, "AMOUNT_RAISED")).isEqualTo(1);

        // iam answers the same proof again (a replayed token): payments has seen it and refuses; the amount stays.
        change(sti, "C-1001", "r3", "SGD", 80_000, "tok-1").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("STEP_UP_INVALID"));
        assertThat(amountOf(sti)).isEqualTo(70_000);

        when(stepUp.consume(anyString(), anyString(), anyString(), eq("tok-bad"), anyString(), anyMap())).thenReturn(new CustomerStepUp.Refused("USED"));
        change(sti, "C-1001", "r4", "SGD", 80_000, "tok-bad").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("STEP_UP_INVALID"));
        when(stepUp.consume(anyString(), anyString(), anyString(), eq("tok-down"), anyString(), anyMap()))
                .thenThrow(new CustomerStepUp.Unavailable("iam down", null));
        change(sti, "C-1001", "r5", "SGD", 80_000, "tok-down").andExpect(status().isServiceUnavailable());
        assertThat(amountOf(sti)).isEqualTo(70_000);
    }

    @Test
    void aChangeOfCurrencyAnotherCustomersPlanAndAStoppedPlanAreRefused() throws Exception {
        String sti = planOf(pmt());
        change(sti, "C-1001", "x1", "USD", 40_000, null).andExpect(status().isUnprocessableContent());
        change(sti, "C-2002", "x2", "SGD", 40_000, null).andExpect(status().isNotFound());
        send("/api/v1/standing-instructions/" + sti + ":stop", "x3", "{\"partyId\":\"C-1001\"}").andExpect(status().isOk());
        change(sti, "C-1001", "x4", "SGD", 40_000, null).andExpect(status().isConflict());
        assertThat(amountOf(sti)).isEqualTo(50_000);
        assertThat(events("payments.standing-instruction.amount-changed.v1")).isZero();
    }

    // ---- #740: the first payment of a plan while it waits for its day ---------------------------------------------------

    private ResultActions act(String sti, String action, String key, String more) throws Exception {
        return send("/api/v1/standing-instructions/" + sti + ":" + action, key, "{\"partyId\":\"C-1001\"" + more + "}");
    }

    private ResultActions shown(String sti) throws Exception {
        return mvc.perform(get("/api/v1/standing-instructions/" + sti).param("partyId", "C-1001").with(service())).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC));
    }

    private long orderAmount(String paymentId) {
        return jdbc.sql("SELECT amount_minor FROM pay_order WHERE payment_id = ?").param(paymentId).query(Long.class).single();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"SG_INTERNAL_OWN", "SG_BILL"})
    void untilItStartsTheFirstPaymentIsThePlansNextOneAndIsInTheListOfPlansOnly(String type) throws Exception {
        String sti = planFor(type, pmt(), "2026-12-19", monthly(3)); // a Saturday: it runs on Monday the 21st
        mvc.perform(get("/api/v1/standing-instructions").param("partyId", "C-1001").with(service())).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].instructionId").value(sti)).andExpect(jsonPath("$.data[0].status").value("ACTIVE"))
                .andExpect(jsonPath("$.data[0].nextOccurrence").value(1)).andExpect(jsonPath("$.data[0].nextRun").value("2026-12-21"))
                .andExpect(jsonPath("$.data[0].amount.amountMinor").value(50_000))
                .andExpect(jsonPath("$.data[0].recurrence.count").value(3));
        mvc.perform(get("/api/v1/scheduled-payments").param("partyId", "C-1001").with(service())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));

        startFirst("2026-12-21");
        shown(sti).andExpect(jsonPath("$.nextOccurrence").value(2)).andExpect(jsonPath("$.nextRun").value("2027-01-19"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"SG_INTERNAL_OWN", "SG_BILL"})
    void aStopBeforeTheFirstDayCancelsTheFirstPaymentTooAndNothingIsSent(String type) throws Exception {
        String first = pmt();
        String sti = planFor(type, first, "2026-12-30", monthly(3));
        act(sti, "stop", "f1", "").andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.status").value("STOPPED"))
                .andExpect(jsonPath("$.cancelledOccurrence").value(1)).andExpect(jsonPath("$.nextRun").doesNotExist());
        assertThat(statusOf(first)).isEqualTo("REJECTED");
        assertThat(events("payments.order.cancelled.v2")).isEqualTo(1);
        assertThat(holdsReference(sti)).isFalse();
        act(sti, "stop", "f1", "").andExpect(status().isOk()).andExpect(jsonPath("$.cancelledOccurrence").value(1)); // the same key: the same answer
        act(sti, "stop", "f2", "").andExpect(status().isOk()).andExpect(jsonPath("$.cancelledOccurrence").doesNotExist());
        assertThat(events("payments.standing-instruction.stopped.v1")).isEqualTo(1);

        NOW.set(day("2026-12-30"));
        assertThat(orders.activateDue(10)).isZero();
        NOW.set(day("2027-02-01"));
        assertThat(instructions.announceDue(10)).isZero();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"SG_INTERNAL_OWN", "SG_BILL"})
    void aSkipBeforeTheFirstDayCancelsOnlyTheFirstPayment(String type) throws Exception {
        String first = pmt();
        String sti = planFor(type, first, "2026-12-30", monthly(3));
        act(sti, "skip", "f0", ",\"occurrence\":2").andExpect(status().isConflict()); // not the next one
        act(sti, "skip", "f1", ",\"occurrence\":1").andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("ACTIVE")).andExpect(jsonPath("$.cancelledOccurrence").value(1))
                .andExpect(jsonPath("$.nextOccurrence").value(2)).andExpect(jsonPath("$.nextRun").value("2027-02-01"));
        act(sti, "skip", "f2", ",\"occurrence\":1").andExpect(status().isOk()).andExpect(jsonPath("$.nextOccurrence").value(2)); // tapped twice
        assertThat(events("payments.standing-instruction.skipped.v1")).isEqualTo(1);
        assertThat(statusOf(first)).isEqualTo("REJECTED");

        NOW.set(day("2026-12-30"));
        assertThat(orders.activateDue(10)).isZero();
        NOW.set(day("2027-02-01"));
        assertThat(instructions.announceDue(10)).isEqualTo(1);
        create(pmt(), type, "2027-02-01", payment(sti, 2)).andExpect(status().isCreated());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"SG_INTERNAL_OWN", "SG_BILL"})
    void aFirstPaymentThatHasStartedGoesOnAndTheAnswerNamesTheOneAfterIt(String type) throws Exception {
        String first = pmt();
        String sti = planFor(type, first, "2026-12-30", monthly(3));
        startFirst("2026-12-30"); // while the customer still sees payment 1 as the next one
        act(sti, "skip", "g1", ",\"occurrence\":1").andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.cancelledOccurrence").doesNotExist()).andExpect(jsonPath("$.nextOccurrence").value(2))
                .andExpect(jsonPath("$.nextRun").value("2027-02-01"));
        assertThat(events("payments.standing-instruction.skipped.v1")).isZero();
        change(sti, "C-1001", "g2", "SGD", 40_000, null).andExpect(status().isOk());
        assertThat(orderAmount(first)).isEqualTo(50_000);
        act(sti, "stop", "g3", "").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("STOPPED"))
                .andExpect(jsonPath("$.cancelledOccurrence").doesNotExist());
        assertThat(statusOf(first)).isEqualTo("INITIATED");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"SG_INTERNAL_OWN", "SG_BILL"})
    void aNewAmountHoldsForTheWaitingFirstPaymentAndARaiseKeepsItsStepUp(String type) throws Exception {
        String first = pmt();
        String sti = planFor(type, first, "2026-12-30", monthly(3));
        change(sti, "C-1001", "h1", "SGD", 40_000, null).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.nextOccurrence").value(1)).andExpect(jsonPath("$.amount.amountMinor").value(40_000));
        assertThat(orderAmount(first)).isEqualTo(40_000);
        change(sti, "C-1001", "h2", "SGD", 70_000, null).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("STEP_UP_REQUIRED"));
        assertThat(orderAmount(first)).isEqualTo(40_000);
        iamAccepts("chl-raise");
        change(sti, "C-1001", "h3", "SGD", 70_000, "tok-1").andExpect(status().isOk());
        assertThat(orderAmount(first)).isEqualTo(70_000);
        assertThat(referenceOf(first)).isEqualTo("chl-raise");
        startFirst("2026-12-30");
        mvc.perform(get("/api/v2/payment-orders/" + first).with(service())).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("INITIATED")).andExpect(jsonPath("$.amount.amountMinor").value(70_000));
    }

    @Test
    void aPlanOfOnePaymentIsActiveUntilThatPaymentStartsAndCanBeStoppedOrSkipped() throws Exception {
        String stopped = planFor("SG_BILL", pmt(), "2026-12-30", monthly(1));
        shown(stopped).andExpect(jsonPath("$.status").value("ACTIVE")).andExpect(jsonPath("$.nextOccurrence").value(1))
                .andExpect(jsonPath("$.nextRun").value("2026-12-30"));
        act(stopped, "stop", "o1", "").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("STOPPED"))
                .andExpect(jsonPath("$.cancelledOccurrence").value(1));
        String skipped = planFor("SG_BILL", pmt(), "2026-12-30", monthly(1));
        act(skipped, "skip", "o2", "").andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("COMPLETED")).andExpect(jsonPath("$.cancelledOccurrence").value(1));
        String paid = planFor("SG_BILL", pmt(), "2026-12-30", monthly(1));
        startFirst("2026-12-30"); // the other two are cancelled
        shown(paid).andExpect(jsonPath("$.status").value("COMPLETED")).andExpect(jsonPath("$.nextRun").doesNotExist());
    }

    @Test
    void aPlanWhoseFirstPaymentWaitsForTheConfirmationCanOnlyBeStopped() throws Exception {
        String first = pmt();
        String sti = planOf(first);
        order(first, "request-authorisation", "").andExpect(status().isOk());
        act(sti, "skip", "w1", "").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("STANDING_INSTRUCTION_STATE_CONFLICT"));
        change(sti, "C-1001", "w2", "SGD", 70_000, "tok-1").andExpect(status().isConflict());
        verify(stepUp, never()).consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap()); // no code is used up
        act(sti, "stop", "w3", "").andExpect(status().isOk()).andExpect(jsonPath("$.cancelledOccurrence").value(1));
        assertThat(statusOf(first)).isEqualTo("EXPIRED");
        assertThat(events("payments.standing-instruction.stopped.v1")).isEqualTo(1);
        order(first, "sign", "{\"stepUpToken\":\"tok-1\"}").andExpect(status().isConflict());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"SG_INTERNAL_OWN", "SG_BILL"})
    void aPlanThatEndsBeforeItsFirstPaymentIsRefused(String type) throws Exception {
        String ends = "{\"recurrence\":{\"frequency\":\"MONTHLY\",\"interval\":1,\"endDate\":\"%s\"}}";
        create(pmt(), type, "2026-12-30", ends.formatted("2026-12-29")).andExpect(status().isUnprocessableContent())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        assertThat(jdbc.sql("SELECT (SELECT count(*) FROM pay_order) + (SELECT count(*) FROM pay_standing_instruction)").query(Long.class)
                .single()).isZero();
        create(pmt(), type, "2026-12-30", ends.formatted("2026-12-30")).andExpect(status().isCreated());
    }

    /** The day comes in the same moment as the stop: the payment is either cancelled with the plan or sent, and the answer says which. */
    @Test
    void aStopAtTheMomentOfTheStartAnswersWhatReallyHappensToTheFirstPayment() throws Exception {
        for (int round = 0; round < 10; round++) {
            NOW.set(day("2026-12-16"));
            String first = pmt();
            String sti = planOf(first);
            NOW.set(day("2026-12-30"));
            String key = "race-" + round;
            try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
                var go = new java.util.concurrent.CyclicBarrier(2);
                var stop = pool.submit(() -> {
                    go.await();
                    return act(sti, "stop", key, "").andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
                });
                var start = pool.submit(() -> {
                    go.await();
                    return orders.activateDue(10);
                });
                boolean cancelled = stop.get(20, java.util.concurrent.TimeUnit.SECONDS).contains("cancelledOccurrence");
                assertThat(start.get(20, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(cancelled ? 0 : 1);
                assertThat(statusOf(first)).isEqualTo(cancelled ? "REJECTED" : "INITIATED");
            }
        }
    }

    // ---- #311: the customer's one-off scheduled payments ----------------------------------------------------------------

    @Test
    void theScheduledListHoldsTheCustomersOwnOneOffsSoonestFirstWithTheShiftedDayAndLeavesOutPlansAndOtherCustomers() throws Exception {
        String saturday = pmt();
        create(saturday, "SG_INTERNAL_OWN", "2026-12-19", null).andExpect(status().isCreated());
        create(pmt(), "SG_INTERNAL_OWN", "2027-01-05", null).andExpect(status().isCreated());
        create(pmt(), "SG_INTERNAL_OWN", "2026-12-28", null).andExpect(status().isCreated());
        create(pmt(), "SG_INTERNAL_OWN", "2026-12-30", MONTHLY_3).andExpect(status().isCreated()); // occurrence 1 of a plan: listed as a plan
        create(pmt(), "SG_INTERNAL_OWN", null, null).andExpect(status().isCreated()); // made now, not scheduled

        String first = mvc.perform(get("/api/v1/scheduled-payments").param("partyId", "C-1001").param("limit", "2").with(service()))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].paymentId").value(saturday)).andExpect(jsonPath("$.data[0].runsOn").value("2026-12-21"))
                .andExpect(jsonPath("$.data[0].amount.amountMinor").value(50_000)).andExpect(jsonPath("$.data[1].runsOn").value("2026-12-28"))
                .andExpect(jsonPath("$.hasNext").value(true)).andReturn().getResponse().getContentAsString();
        String cursor = com.jayway.jsonpath.JsonPath.read(first, "$.nextCursor");
        mvc.perform(get("/api/v1/scheduled-payments").param("partyId", "C-1001").param("limit", "2").param("cursor", cursor).with(service()))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].runsOn").value("2027-01-05")).andExpect(jsonPath("$.hasNext").value(false));

        mvc.perform(get("/api/v1/scheduled-payments").param("partyId", "C-2002").with(service())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
        mvc.perform(get("/api/v1/scheduled-payments").param("partyId", "C-1001").param("limit", "0").with(service()))
                .andExpect(status().isUnprocessableContent());
        mvc.perform(get("/api/v1/scheduled-payments").param("partyId", "C-1001").param("cursor", "not-a-cursor").with(service()))
                .andExpect(status().isUnprocessableContent());
    }

    /** #723: a payment that waits for its day names its payee as it was typed, masked; one without a name says none. */
    @Test
    void theScheduledListNamesThePayeeMasked() throws Exception {
        String named = pmt();
        create(named, "SG_INTERNAL_OWN", "2026-12-21", null).andExpect(status().isCreated());
        jdbc.sql("UPDATE pay_order SET creditor = creditor || '{\"name\":\"Lim Mei Ling\"}'::jsonb WHERE payment_id = ?").param(named).update();
        create(pmt(), "SG_INTERNAL_OWN", "2026-12-28", null).andExpect(status().isCreated());
        mvc.perform(get("/api/v1/scheduled-payments").param("partyId", "C-1001").with(service())).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.data[0].payeeName").value("Lim M*** L***"))
                .andExpect(jsonPath("$.data[1].payeeName").doesNotExist());
    }

    /** A plan names its payee as the customer confirmed it with the first payment: a person masked, a biller in full, no name when none is stored. */
    @Test
    void aPlanNamesItsPayeeByTheSameRuleAsAScheduledPayment() throws Exception {
        String toAPerson = pmt();
        String person = planOf(toAPerson);
        String toABiller = pmt();
        String biller = planOf(toABiller);
        String unnamed = planOf(pmt());
        jdbc.sql("UPDATE pay_order SET creditor = creditor || '{\"name\":\"Lim Mei Ling\"}'::jsonb WHERE payment_id = ?").param(toAPerson).update();
        jdbc.sql("UPDATE pay_order SET creditor = '{\"kind\":\"BILLER\",\"billerCode\":\"SP-SERVICES\",\"name\":\"SP Services\"}'::jsonb "
                + "WHERE payment_id = ?").param(toABiller).update();

        String list = mvc.perform(get("/api/v1/standing-instructions").param("partyId", "C-1001").with(service())).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andReturn().getResponse().getContentAsString();
        assertThat(list).doesNotContain("Lim Mei Ling");
        assertThat(nameIn(list, person)).containsExactly("Lim M*** L***");
        assertThat(nameIn(list, biller)).containsExactly("SP Services");
        assertThat(nameIn(list, unnamed)).isEmpty();

        // the answer to a change carries the name too, so the app keeps it on the screen
        change(person, "C-1001", "n1", "SGD", 40_000, null).andExpect(status().isOk()).andExpect(jsonPath("$.payeeName").value("Lim M*** L***"));
    }

    private static java.util.List<String> nameIn(String list, String sti) {
        return com.jayway.jsonpath.JsonPath.read(list, "$.data[?(@.instructionId == '" + sti + "' && @.payeeName)].payeeName");
    }

    @Test
    void theChannelBffWithOnlyTheCustomerScopesReachesItsOwnCustomersEndpointsAndNoOneElses() throws Exception {
        String id = pmt();
        create(id, "SG_INTERNAL_OWN", "2026-12-23", null).andExpect(status().isCreated());
        create(pmt(), "SG_INTERNAL_OWN", "2026-12-30", MONTHLY_3).andExpect(status().isCreated()); // a plan, for the standing-instruction list
        String own = "C-1001";
        String other = "C-2002";

        // The catalogue and the checks of a biller (M3 checks 3 and 8).
        mvc.perform(get("/api/v1/billers").with(bff()).header("X-Customer-Id", own)).andExpect(status().isOk());
        mvc.perform(get("/api/v2/payment-types").with(bff()).header("X-Customer-Id", own)).andExpect(status().isOk()); // the pay methods
        mvc.perform(post("/api/v1/billers/SP-SERVICES:check-reference").with(bff()).header("X-Customer-Id", own)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reference\":\"12345678\"}")).andExpect(result ->
                        assertThat(result.getResponse().getStatus()).isNotIn(401, 403));

        // Lists: the customer's own party only; another party is refused, not an empty list.
        mvc.perform(get("/api/v1/scheduled-payments").param("partyId", own).with(bff()).header("X-Customer-Id", own))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].paymentId").value(id));
        mvc.perform(get("/api/v1/scheduled-payments").param("partyId", other).with(bff()).header("X-Customer-Id", own))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("PARTY_FORBIDDEN"));
        mvc.perform(get("/api/v1/standing-instructions").param("partyId", own).with(bff()).header("X-Customer-Id", own))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").isNotEmpty());
        mvc.perform(get("/api/v1/standing-instructions").param("partyId", other).with(bff()).header("X-Customer-Id", own))
                .andExpect(status().isForbidden());

        // Reading and cancelling a scheduled payment: another customer's order looks like none, and a body that names someone else is refused.
        mvc.perform(get("/api/v2/payment-orders/" + id).with(bff()).header("X-Customer-Id", own)).andExpect(status().isOk());
        mvc.perform(get("/api/v2/payment-orders/" + id).with(bff()).header("X-Customer-Id", other)).andExpect(status().isNotFound());
        mvc.perform(post("/api/v2/payment-orders/" + id + ":cancel").with(bff()).header("X-Customer-Id", own).header("Idempotency-Key", "b1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"partyId\":\"" + other + "\"}")).andExpect(status().isForbidden());
        assertThat(statusOf(id)).isEqualTo("SCHEDULED");
        mvc.perform(post("/api/v2/payment-orders/" + id + ":cancel").with(bff()).header("X-Customer-Id", own).header("Idempotency-Key", "b2")
                .contentType(MediaType.APPLICATION_JSON).content("{\"partyId\":\"" + own + "\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.reasonCode").value("CANCELLED_BY_CUSTOMER"));

        // The broad endpoints stay closed to the BFF: creating an order, and the process-only occurrence report.
        mvc.perform(post("/api/v2/payment-orders/" + id + ":activate").with(bff()).header("X-Customer-Id", own).header("Idempotency-Key", "b3"))
                .andExpect(status().isForbidden());
    }
}
