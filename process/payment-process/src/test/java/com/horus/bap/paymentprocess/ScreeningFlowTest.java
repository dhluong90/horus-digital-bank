package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import java.time.Duration;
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
 * #305: Satish Kumar (C-1001) pays S$250.00 to Lim Mei Ling at DBS. The screening stage asks the screening port about her: clear goes on
 * to the hub; a possible hit holds the order for compliance and nothing is sent; a true hit blocks it; an outage rejects it (fails closed).
 */
@SpringBootTest(properties = {"payment-process.downstream.payments-url=http://unused", "payment-process.downstream.ledger-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=100ms", "payment-process.hub-wait.status-timeout=PT1S",
        "payment-process.hub-wait.max-queries=1", "payment-process.hub-wait.tick=PT1S", "payment-process.hub-wait.pending-tick=PT1S"})
@ActiveProfiles("dev")
@AutoConfigureMockMvc
class ScreeningFlowTest {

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
    @Autowired com.horus.bap.paymentprocess.application.service.OrderEventCorrelator events;
    @Autowired ObjectMapper json;
    @Autowired CaseStore cases;
    @Autowired ProcessEngine engine;

    private PaymentProcessDrain processes;

    @BeforeEach
    void reset() {
        downstream.reset();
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
    void anOwnAccountTransferCompletesWithoutAnyScreeningCall() throws Exception {
        // Given Satish moves S$1.00 from Everyday to his own Savings (no counterparty name)
        String body = "{\"paymentType\":\"INTERNAL_TRANSFER\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\",\"creditorAccountId\":\""
                + FakeDownstreams.SAVINGS + "\",\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":100}}";
        MvcResult r = processes.track(mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", "k-scr-own")
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn());
        String id = json.readTree(r.getResponse().getContentAsString()).get("paymentId").asString();
        // Then it completes, the screening was never asked, and the limit step still ran
        assertThat(awaitFinished(id).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.screened).isEmpty();
        assertThat(downstream.calls).contains("reserveLimit");
        // And payments holds the record of the exemption: the customer and both accounts; payments adds the rule and the product list from its own config (D-110)
        assertThat(downstream.exemptionAudits.get(id)).containsExactly("C-1001", FakeDownstreams.EVERYDAY, FakeDownstreams.SAVINGS);
    }

    @Test
    void anOwnAccountTransferIsScreenedWhenPaymentsCannotRecordTheExemption() throws Exception {
        // Given payments cannot write the audit record
        downstream.exemptionAuditDown = true;
        String body = "{\"paymentType\":\"INTERNAL_TRANSFER\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\",\"creditorAccountId\":\""
                + FakeDownstreams.SAVINGS + "\",\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":100}}";
        MvcResult r = processes.track(mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", "k-scr-own-down")
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn());
        String id = json.readTree(r.getResponse().getContentAsString()).get("paymentId").asString();
        // Then the payment is screened, not exempted, and no record exists
        awaitFinished(id);
        assertThat(downstream.screened).hasSize(1);
        assertThat(downstream.exemptionAudits).doesNotContainKey(id);
    }

    @Test
    void aClearAnswerSendsThePaymentAndTheCreditorWasScreened() throws Exception {
        JsonNode c = awaitFinished(startPayment("k-scr-clear"));
        assertThat(c.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.screened).containsExactly("Lim Mei Ling");
        assertThat(downstream.calls).containsOnlyOnce("submitToHub").doesNotContain("holdForReview", "blockOrder");
    }

    @Test
    void aPossibleHitHoldsTheOrderForComplianceAndNothingIsSent() throws Exception {
        downstream.screeningAnswer = ScreeningPort.ScreeningStatus.POSSIBLE_HIT;
        String id = startPayment("k-scr-hold");
        org.awaitility.Awaitility.await("order " + id + " held").atMost(java.time.Duration.ofSeconds(20))
                .until(() -> "PENDING_REVIEW".equals(downstream.statusOf(id, "none")));
        assertThat(json.readTree(mvc.perform(get("/process/v1/payments/" + id).with(satish())).andReturn().getResponse().getContentAsString())
                .get("status").asString()).isEqualTo("PENDING");
        assertThat(downstream.calls).contains("holdForReview").doesNotContain("submitToHub", "reserveLimit");

        // what follows a decision is in HeldPaymentFlowTest; here it only ends the case
        downstream.approveRefusal(id);
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(10)).until(() -> events.handleMessage(
                "{\"id\":\"evt-hold\",\"type\":\"payments.order.blocked.v2\",\"tenantid\":\"bank-a\",\"data\":{\"paymentId\":\"" + id + "\"}}")
                == com.horus.bap.paymentprocess.application.service.OrderEventCorrelator.Result.CORRELATED);
        assertThat(awaitFinished(id).get("status").asString()).isEqualTo("REJECTED");
    }

    @Test
    void aTrueHitBlocksTheOrderAndTheCaseIsRejectedWithTheGenericText() throws Exception {
        downstream.screeningAnswer = ScreeningPort.ScreeningStatus.TRUE_HIT;
        String id = startPayment("k-scr-block");
        JsonNode c = awaitFinished(id);
        assertThat(c.get("status").asString()).isEqualTo("REJECTED");
        assertThat(c.get("reasonCode").asString()).isEqualTo("PAYMENT_BLOCKED");
        assertThat(downstream.calls).contains("blockOrder").doesNotContain("submitToHub");
        assertThat(downstream.v2.get(id).status).isEqualTo("BLOCKED");
    }

    @Test
    void aScreeningThatIsDownRejectsTheOrderBecauseTheStageFailsClosed() throws Exception {
        downstream.screeningDown = true;
        String id = startPayment("k-scr-down");
        JsonNode c = awaitFinished(id);
        assertThat(c.get("status").asString()).isEqualTo("REJECTED");
        assertThat(c.get("reasonCode").asString()).isEqualTo("SCREENING_UNAVAILABLE");
        assertThat(downstream.calls).contains("rejectOrder").doesNotContain("submitToHub");
    }

    private String startProxyPayment(String key) throws Exception {
        String body = "{\"paymentType\":\"SG_P2P\",\"payeeId\":\"" + FakeDownstreams.SAVED_PAYNOW_PAYEE + "\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY
                + "\",\"proxyLookupId\":\"pxl_01JZ9K3Q7M8T3V5R4N6P2B1CFB\",\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":2500}}";
        MvcResult r = processes.track(mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn());
        assertThat(r.getResponse().getStatus()).isEqualTo(202);
        return json.readTree(r.getResponse().getContentAsString()).get("paymentId").asString();
    }

    /** A PayNow proxy carries no creditor name from the channel: the registered name payments holds is what is screened, and the customer sees only the masked one. */
    @Test
    void aProxyPaymentIsScreenedOnTheRegisteredNameAndTheCustomerSeesOnlyTheMaskedOne() throws Exception {
        String id = startProxyPayment("k-scr-proxy");
        JsonNode c = awaitFinished(id);
        assertThat(c.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.screened).containsExactly("Tan Wei Ming");
        assertThat(c.toString()).doesNotContain("Tan Wei Ming");
    }

    /** The hub gave no name: nothing is asked of the screening (it would answer 400), and the order is rejected with a reason of its own. */
    @Test
    void aProxyPaymentWithNoRegisteredNameIsRejectedFailClosedWithItsOwnReason() throws Exception {
        downstream.proxyRegisteredName = null;
        String id = startProxyPayment("k-scr-proxy-noname");
        JsonNode c = awaitFinished(id);
        assertThat(c.get("status").asString()).isEqualTo("REJECTED");
        assertThat(c.get("reasonCode").asString()).isEqualTo("SCREENING_NAME_UNAVAILABLE");
        assertThat(downstream.screened).isEmpty();
        assertThat(downstream.calls).doesNotContain("submitToHub");
    }

    /** #549: a lookup that belongs to another customer is never screened; the order is rejected fail closed. */
    @Test
    void aProxyPaymentOnAnotherCustomersLookupIsRejectedAndNothingIsScreened() throws Exception {
        downstream.proxyLookupParty = "C-9999";
        JsonNode c = awaitFinished(startProxyPayment("k-scr-proxy-other"));
        assertThat(c.get("status").asString()).isEqualTo("REJECTED");
        assertThat(c.get("reasonCode").asString()).isEqualTo("SCREENING_UNAVAILABLE");
        assertThat(downstream.screened).isEmpty();
        assertThat(downstream.calls).doesNotContain("submitToHub");
    }
}
