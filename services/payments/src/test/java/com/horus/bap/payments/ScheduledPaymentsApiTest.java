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
import com.horus.bap.payments.application.port.out.PaymentHub;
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
    @Autowired StandingInstructionUseCase instructions;
    @MockitoBean PaymentHub hub;
    @MockitoBean CoreHolds holds;

    @BeforeEach
    void setUp() {
        NOW.set(day("2026-12-16"));
        jdbc.sql("TRUNCATE pay_order, pay_idempotency, pay_outbox, pay_standing_instruction CASCADE").update();
    }

    /** 10:00 in Singapore on the date. */
    static Instant day(String date) {
        return Instant.parse(date + "T02:00:00Z");
    }

    static RequestPostProcessor service() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payments.write"), new SimpleGrantedAuthority("SCOPE_svc:payments.read"));
    }

    private ResultActions create(String paymentId, String type, String date, String schedule) throws Exception {
        String body = """
                {"paymentId":"%s","paymentType":"%s","partyId":"C-1001",
                 "debtorAccount":{"accountId":"acc_01JD00000000000000000000A1","name":"Tan Wei Ming"},
                 "amount":{"currency":"SGD","amountMinor":50000},
                 "creditor":{"kind":"ACCOUNT","accountNumber":"100-300001-1"},
                 "uetr":"%s","endToEndId":"E2E%s"%s%s}"""
                .formatted(paymentId, type, UUID.randomUUID(), paymentId.substring(4, 20),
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
        send("/api/v2/payment-orders/" + id + ":cancel", "c3", "{\"partyId\":\"C-1001\"}").andExpect(status().isConflict());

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
                .andExpect(jsonPath("$.nextOccurrence").value(2)).andExpect(jsonPath("$.nextRun").value("2027-02-01"))
                .andExpect(jsonPath("$.firstDate").value("2026-12-30"));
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
}
