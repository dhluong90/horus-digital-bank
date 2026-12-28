package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort;
import com.horus.bap.paymentprocess.domain.model.RuleDecisionRecord;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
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
 * #329: Satish Kumar (C-1001) pays S$250.00 to Lim Mei Ling at DBS. Every rule decision of the payment (eligibility, account checks,
 * duplicate, cooling-off, screening, scam, limits, step-up, notification) is queued in the step's transaction and reaches payments' trace
 * after commit with the rule set and version that decided. Payments being down delays the trace but never stops the payment.
 */
@SpringBootTest(properties = {"payment-process.downstream.payments-url=http://unused", "payment-process.downstream.ledger-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=100ms", "payment-process.rule-decisions.sweep-interval=200ms",
        "payment-process.rule-decisions.initial-backoff=200ms", "payment-process.rule-decisions.max-backoff=400ms",
        "payment-process.rule-decisions.max-attempts=50"})
@ActiveProfiles("dev")
@AutoConfigureMockMvc
class RuleDecisionTraceFlowTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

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
    @Autowired ObjectMapper json;
    @Autowired CaseStore cases;
    @Autowired ProcessEngine engine;
    @Autowired JdbcClient jdbc;

    private PaymentProcessDrain processes;

    @BeforeEach
    void reset() {
        downstream.reset();
        jdbc.sql("DELETE FROM prc_rule_decision_outbox").update();
        processes = new PaymentProcessDrain(cases, engine, json);
    }

    @AfterEach
    void drain() {
        processes.drain();
    }

    static RequestPostProcessor satish() {
        return ExchangedTokens.jwt("bank-a", "C-1001").authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payment.start"), new SimpleGrantedAuthority("SCOPE_svc:payment.read"),
                new SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL"));
    }

    private String startPayment(String key) throws Exception {
        String body = "{\"paymentType\":\"SG_FAST_ACCOUNT\",\"payeeId\":\"" + FakeDownstreams.SAVED_PAYEE + "\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\","
                + "\"creditorAccount\":{\"accountNumber\":\"0123456789\",\"bankCode\":\"DBSSSGSG\",\"name\":\"Lim Mei Ling\"},"
                + "\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":25000}}";
        MvcResult r = processes.track(mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn());
        assertThat(r.getResponse().getStatus()).isEqualTo(202);
        return json.readTree(r.getResponse().getContentAsString()).get("paymentId").asString();
    }

    private JsonNode awaitFinished(String id) throws Exception {
        processes.awaitEnded(id);
        return json.readTree(mvc.perform(get("/process/v1/payments/" + id).with(satish())).andReturn().getResponse().getContentAsString());
    }

    @Test
    void everyRuleDecisionOfACompletedPaymentReachesTheTraceWithItsRuleSetVersion() throws Exception {
        String id = startPayment("k-rdt-ok");
        assertThat(awaitFinished(id).get("status").asString()).isEqualTo("COMPLETED");

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(stagesOf(id))
                .contains("ELIGIBILITY", "ACCOUNT_VALIDATION", "PAYEE_CONFIRMATION", "DUPLICATE_CHECK", "SCREENING", "LIMITS", "STEP_UP"));
        List<RuleDecisionRecord> decisions = downstream.ruleDecisionsOf(id);
        assertThat(decisions).allSatisfy(d -> {
            assertThat(d.ruleSetVersion()).as("the version that decided").isGreaterThanOrEqualTo(1);
            assertThat(d.tenantId()).isEqualTo("bank-a");
            assertThat(d.decisionKey()).startsWith(d.stage() + ":");
            assertThat(d.outcome()).isNotBlank();
        });
        RuleDecisionRecord screening = decisions.stream().filter(d -> d.stage().equals("SCREENING")).findFirst().orElseThrow();
        assertThat(screening.ruleSet()).isEqualTo("pay-screening");
        assertThat(screening.ruleId()).as("the rule that matched").isNotBlank();
        assertThat(downstream.ruleDecisions).as("one row per decision key").hasSize(decisions.size());
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(
                jdbc.sql("SELECT count(*) FROM prc_rule_decision_outbox WHERE payment_id = :p AND status = 'SENT'").param("p", id)
                        .query(Integer.class).single()).isEqualTo(decisions.size()));
    }

    @Test
    void aBlockedPaymentShowsTheScreeningDecisionThatBlockedIt() throws Exception {
        downstream.screeningAnswer = ScreeningPort.ScreeningStatus.TRUE_HIT;
        String id = startPayment("k-rdt-block");
        assertThat(awaitFinished(id).get("status").asString()).isEqualTo("REJECTED");

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(stagesOf(id)).contains("SCREENING"));
        assertThat(downstream.ruleDecisionsOf(id)).filteredOn(d -> d.stage().equals("SCREENING"))
                .singleElement().satisfies(d -> assertThat(d.outcome()).isNotEqualTo("ALLOW"));
    }

    @Test
    void whenPaymentsIsDownThePaymentStillCompletesAndTheDecisionsArriveWhenItIsBack() throws Exception {
        downstream.ruleDecisionsDown = true;
        String id = startPayment("k-rdt-down");
        assertThat(awaitFinished(id).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.ruleDecisionsOf(id)).isEmpty();

        downstream.ruleDecisionsDown = false;
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(stagesOf(id)).contains("SCREENING", "LIMITS"));
    }

    private List<String> stagesOf(String id) {
        return downstream.ruleDecisionsOf(id).stream().map(RuleDecisionRecord::stage).toList();
    }
}
