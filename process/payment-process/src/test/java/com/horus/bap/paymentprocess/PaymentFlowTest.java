package com.horus.bap.paymentprocess;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The payment-order process end to end: the real Process Engine and Rule Engine on a real PostgreSQL, with payments and
 * ledger stood in by {@link FakeDownstreams}. Amounts are Satish Kumar's (C-1001) from the rule card: S$200.00 goes through,
 * S$3,500.00 is declined by the pay-limits rule set before any hold is placed.
 */
@SpringBootTest(properties = {"payment-process.downstream.payments-url=http://unused", "payment-process.downstream.ledger-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=100ms", "logging.level.io.github.dhluong90.bpm.process=DEBUG"})
@ActiveProfiles("dev")
@AutoConfigureMockMvc
class PaymentFlowTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    static final String SPEC = "api/openapi.yaml";

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=payment_process");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        FakeDownstreams fakeDownstreams() {
            return new FakeDownstreams();
        }

        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("tests use the jwt() post processor");
            };
        }
    }

    @Autowired MockMvc mvc;
    @Autowired FakeDownstreams downstream;
    @Autowired JdbcClient jdbc;
    @Autowired ObjectMapper json;

    @BeforeEach
    void reset() {
        downstream.reset();
    }

    static RequestPostProcessor satish() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1001")).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payment.start"), new SimpleGrantedAuthority("SCOPE_svc:payment.read"),
                new SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL"));
    }

    static RequestPostProcessor rohan() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1002")).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payment.read"), new SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL"));
    }

    private static String body(long minor, String to) {
        return "{\"paymentType\":\"INTERNAL_TRANSFER\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\",\"creditorAccountId\":\""
                + to + "\",\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":" + minor
                + "},\"remittanceInformation\":{\"unstructured\":\"Top up savings\"}}";
    }

    private MvcResult start(String key, String body) throws Exception {
        return mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
    }

    private JsonNode awaitFinished(String paymentId) throws Exception {
        long end = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (System.nanoTime() < end) {
            JsonNode c = json.readTree(mvc.perform(get("/process/v1/payments/" + paymentId).with(satish())).andReturn().getResponse()
                    .getContentAsString());
            if (!"PENDING".equals(c.path("status").asString())) {
                return c;
            }
            Thread.sleep(150);
        }
        throw new AssertionError("payment " + paymentId + " did not finish");
    }

    @Test
    void parentBpmnPassesLinter() throws Exception {
        String xml = new org.springframework.core.io.ClassPathResource("processes/payment-order.bpmn")
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(new com.horus.bap.paymentprocess.application.service.BpmnSubprocessLinter().lintParent(xml))
                .isEmpty();
    }

    @Test
    void aTransferWithinTheLimitCompletes() throws Exception {
        MvcResult accepted = start("k-200", body(20_000, FakeDownstreams.SAVINGS));
        assertThat(accepted.getResponse().getStatus()).isEqualTo(202);
        String id = json.readTree(accepted.getResponse().getContentAsString()).get("paymentId").asString();
        assertThat(accepted.getResponse().getHeader("Location")).isEqualTo("/process/v1/payments/" + id);

        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(done.at("/limitDecision/outcome").asString()).isEqualTo("ALLOW");
        assertThat(done.at("/limitDecision/ruleSet").asString()).isEqualTo("pay-limits");
        assertThat(done.at("/limitDecision/ruleSetVersion").asInt()).isEqualTo(1);
        assertThat(downstream.calls).containsExactly(
                "createOrder", "partyFacts", "accountFacts", "accountRelationship", "accountFacts",
                "placeHold", "accountFacts", "capture", "completeOrder", "sendAlert");
        mvc.perform(get("/process/v1/payments/" + id).with(satish())).andExpect(openApi().isValid(SPEC));
    }

    @Test
    void aTransferOverTheDailyLimitIsDeclinedBeforeAnyHold() throws Exception {
        MvcResult accepted = start("k-3500", body(350_000, FakeDownstreams.SAVINGS));
        String id = json.readTree(accepted.getResponse().getContentAsString()).get("paymentId").asString();

        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("LIMIT_EXCEEDED");
        assertThat(done.at("/limitDecision/outcome").asString()).isEqualTo("DECLINE");
        assertThat(done.at("/limitDecision/ruleId").asString()).isEqualTo("LIM-INT-DAILY");
        assertThat(downstream.calls).containsExactly(
                "createOrder", "partyFacts", "accountFacts", "accountRelationship", "accountFacts",
                "rejectOrder", "sendAlert");
        // The S$3,500 order is the day's only one: S$0 used, the whole S$3,000 left, reset at the next Singapore midnight.
        assertThat(done.at("/limit/daily/currency").asString()).isEqualTo("SGD");
        assertThat(done.at("/limit/daily/amountMinor").asLong()).isEqualTo(300_000);
        assertThat(done.at("/limit/usedToday/amountMinor").asLong()).isEqualTo(0);
        assertThat(done.at("/limit/remaining/amountMinor").asLong()).isEqualTo(300_000);
        java.time.ZonedDateTime resets = java.time.Instant.parse(done.at("/limit/resetsAt").asString()).atZone(java.time.ZoneId.of("Asia/Singapore"));
        assertThat(resets.toLocalTime()).isEqualTo(java.time.LocalTime.MIDNIGHT);
        assertThat(resets.toInstant()).isAfter(java.time.Instant.now());
        assertThat(resets.toInstant()).isBefore(java.time.Instant.now().plus(java.time.Duration.ofHours(24).plusSeconds(1)));
    }

    @Test
    void aRefusedHoldRejectsThePayment() throws Exception {
        // Within the S$3,000 daily limit but above what the account holds: a distinct reason from LIMIT_EXCEEDED.
        downstream.everydayBalanceMinor = 100_000;
        MvcResult accepted = start("k-2000", body(200_000, FakeDownstreams.SAVINGS));
        String id = json.readTree(accepted.getResponse().getContentAsString()).get("paymentId").asString();

        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(downstream.calls).containsExactly(
                "createOrder", "partyFacts", "accountFacts", "accountRelationship", "accountFacts",
                "placeHold", "rejectOrder", "sendAlert");
    }

    @Test
    void suspendedPartyAndClosedRailCreditorAreRejected() throws Exception {
        downstream.forcePartySuspended = true;
        MvcResult suspended = start("k-susp", body(10_000, FakeDownstreams.SAVINGS));
        String suspId = json.readTree(suspended.getResponse().getContentAsString()).get("paymentId").asString();
        JsonNode suspDone = awaitFinished(suspId);
        assertThat(suspDone.get("status").asString()).isEqualTo("REJECTED");
        assertThat(suspDone.get("reasonCode").asString()).isEqualTo("CUSTOMER_NOT_ELIGIBLE");
        assertThat(downstream.calls).containsExactly("createOrder", "partyFacts", "rejectOrder", "sendAlert");

        downstream.reset();
        downstream.forceCreditorClosedOnRail = true;
        MvcResult railFail = start("k-rail-closed", body(10_000, FakeDownstreams.SAVINGS));
        String railId = json.readTree(railFail.getResponse().getContentAsString()).get("paymentId").asString();
        JsonNode railDone = awaitFinished(railId);
        assertThat(railDone.get("status").asString()).isEqualTo("REJECTED");
        assertThat(railDone.get("reasonCode").asString()).isEqualTo("CREDITOR_CANNOT_RECEIVE");
        assertThat(downstream.calls).containsExactly(
                "createOrder", "partyFacts", "accountFacts", "accountRelationship", "accountFacts",
                "placeHold", "accountFacts", "rejectOrder", "sendAlert");
    }

    @Test
    void forcedFailureAtGatewayRoutesToRepairStub() throws Exception {
        downstream.forcePostingSyncPending = true;
        MvcResult accepted = start("k-repair", body(10_000, FakeDownstreams.SAVINGS));
        String id = json.readTree(accepted.getResponse().getContentAsString()).get("paymentId").asString();

        long end = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        String stage = "";
        while (System.nanoTime() < end) {
            stage = jdbc.sql("SELECT stage FROM prc_payment_case WHERE payment_id = ?").param(id).query(String.class).single();
            if ("REPAIR".equals(stage)) {
                break;
            }
            Thread.sleep(100);
        }
        assertThat(stage).isEqualTo("REPAIR");
        assertThat(downstream.calls).doesNotContain("completeOrder", "rejectOrder");
    }

    @Test
    void theSameKeyReturnsTheSameAnswerAndStartsOneProcess() throws Exception {
        MvcResult first = start("k-replay", body(10_000, FakeDownstreams.SAVINGS));
        MvcResult second = start("k-replay", body(10_000, FakeDownstreams.SAVINGS));
        assertThat(second.getResponse().getStatus()).isEqualTo(200);
        assertThat(second.getResponse().getHeader("Idempotency-Replayed")).isEqualTo("true");
        assertThat(second.getResponse().getContentAsString()).isEqualTo(first.getResponse().getContentAsString());
        String id = json.readTree(first.getResponse().getContentAsString()).get("paymentId").asString();
        awaitFinished(id);
        assertThat(jdbc.sql("SELECT count(*) FROM prc_payment_case").query(Long.class).single()).isEqualTo(1L);
        assertThat(downstream.calls.stream().filter("createOrder"::equals).count()).isEqualTo(1);
    }

    @Test
    void theSameKeyWithAnotherBodyIsRefused() throws Exception {
        MvcResult first = start("k-mismatch", body(10_000, FakeDownstreams.SAVINGS));
        awaitFinished(json.readTree(first.getResponse().getContentAsString()).get("paymentId").asString());
        MvcResult other = start("k-mismatch", body(10_100, FakeDownstreams.SAVINGS));
        assertThat(other.getResponse().getStatus()).isEqualTo(422);
        assertThat(other.getResponse().getContentAsString()).contains("IDEMPOTENCY_KEY_REUSE_MISMATCH");
    }

    @Test
    void anAccountThatIsNotTheCallersIsRefused() throws Exception {
        mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", "k-other")
                        .contentType(MediaType.APPLICATION_JSON).content(body(10_000, "acc_01JD00000000000000000000R1")))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("ACCOUNT_NOT_OWNED"))
                .andExpect(openApi().isValid(SPEC));
    }

    @Test
    void anotherCustomerCannotReadTheCase() throws Exception {
        MvcResult accepted = start("k-private", body(10_000, FakeDownstreams.SAVINGS));
        String id = json.readTree(accepted.getResponse().getContentAsString()).get("paymentId").asString();
        awaitFinished(id);
        mvc.perform(get("/process/v1/payments/" + id).with(rohan())).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PAYMENT_NOT_FOUND")).andExpect(openApi().isValid(SPEC));
    }

    @Test
    void aCallWithoutTheScopeIsRefused() throws Exception {
        mvc.perform(post("/process/v1/payments").with(rohan()).header("Idempotency-Key", "k-noscope")
                .contentType(MediaType.APPLICATION_JSON).content(body(10_000, FakeDownstreams.SAVINGS))).andExpect(status().isForbidden());
    }
}
