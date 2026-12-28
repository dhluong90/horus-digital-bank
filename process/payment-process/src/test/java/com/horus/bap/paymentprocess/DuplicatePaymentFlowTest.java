package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.horus.bap.paymentprocess.application.port.out.CaseStore;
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
 * #303: Satish Kumar (C-1001) pays S$250.00 to Lim Mei Ling at DBS and sent the same payment minutes ago. The case waits in PENDING for his
 * second confirmation; confirmed it is sent, declined or unanswered it ends REJECTED with nothing sent.
 */
@SpringBootTest(properties = {"payment-process.downstream.payments-url=http://unused", "payment-process.downstream.ledger-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=100ms", "payment-process.hub-wait.status-timeout=PT1S",
        "payment-process.hub-wait.max-queries=1", "payment-process.hub-wait.tick=PT1S",
        "payment-process.hub-wait.pending-tick=PT1S", "payment-process.duplicate.answer-timeout=PT8S"})
@ActiveProfiles("dev")
@AutoConfigureMockMvc
class DuplicatePaymentFlowTest {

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
    @Autowired com.horus.bap.paymentprocess.application.port.out.StepUpRequirements requirements;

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
                new SimpleGrantedAuthority("SCOPE_svc:payment.start"), new SimpleGrantedAuthority("SCOPE_svc:payment.duplicate-answer"), new SimpleGrantedAuthority("SCOPE_svc:payment.read"),
                new SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL"));
    }

    static RequestPostProcessor rohan() {
        return ExchangedTokens.jwt("bank-a", "C-1002").authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payment.start"), new SimpleGrantedAuthority("SCOPE_svc:payment.duplicate-answer"), new SimpleGrantedAuthority("SCOPE_svc:payment.read"),
                new SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL"));
    }

    private static String toDbs(long minor) {
        return "{\"paymentType\":\"SG_FAST_ACCOUNT\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\","
                + "\"creditorAccount\":{\"accountNumber\":\"0123456789\",\"bankCode\":\"DBSSSGSG\",\"name\":\"Lim Mei Ling\"},"
                + "\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":" + minor + "}}";
    }

    private String startPayment(String key, long minor) throws Exception {
        return startPayment(key, minor, FakeDownstreams.SAVED_PAYEE);
    }

    private String startPayment(String key, long minor, String payeeId) throws Exception {
        String body = payeeId == null ? toDbs(minor) : toDbs(minor).replaceFirst("\\{", "{\"payeeId\":\"" + payeeId + "\",");
        MvcResult r = processes.track(mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn());
        assertThat(r.getResponse().getStatus()).isEqualTo(202);
        return json.readTree(r.getResponse().getContentAsString()).get("paymentId").asString();
    }

    private int answer(String id, String key, boolean confirmed, RequestPostProcessor who) throws Exception {
        return mvc.perform(post("/process/v1/payments/" + id + "/duplicate-answer").with(who).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("{\"confirmed\":" + confirmed + "}")).andReturn().getResponse().getStatus();
    }

    private void awaitPrompt(String id) {
        await("duplicate prompt for " + id).atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(100)).until(() -> {
            JsonNode n = json.readTree(mvc.perform(get("/process/v1/payments/" + id).with(satish())).andReturn().getResponse().getContentAsString());
            return n.hasNonNull("duplicate");
        });
    }

    private int answerWhenWaiting(String id, String key, boolean confirmed) throws Exception {
        awaitPrompt(id);
        int[] status = new int[1];
        await("answer delivered").atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(200)).until(() -> {
            status[0] = answer(id, key, confirmed, satish());
            return status[0] != 409;
        });
        return status[0];
    }

    private java.util.List<String> audit(String id) {
        return jdbc.sql("SELECT event || ':' || actor FROM prc_duplicate_audit WHERE payment_id = :p ORDER BY id").param("p", id)
                .query(String.class).list();
    }

    private void earlier() {
        downstream.duplicateOf = new com.horus.bap.paymentprocess.application.port.out.DuplicateLookup.Earlier("pay_earlier", "SG_FAST_ACCOUNT",
                com.horus.bap.commons.money.Money.ofMinor("SGD", 25_000), "Lim M***", java.time.Instant.now().minusSeconds(120));
    }

    private JsonNode awaitFinished(String id) throws Exception {
        processes.awaitEnded(id);
        return json.readTree(mvc.perform(get("/process/v1/payments/" + id).with(satish())).andReturn().getResponse().getContentAsString());
    }

    @Test
    void aRepeatedS250PaymentWaitsAndShowsOnlyTheEarlierSummaryThenSendsWhenConfirmed() throws Exception {
        earlier();
        String id = startPayment("k-dup-ok", 25_000);
        awaitPrompt(id);

        JsonNode waiting = json.readTree(mvc.perform(get("/process/v1/payments/" + id).with(satish())).andReturn().getResponse().getContentAsString());
        assertThat(waiting.get("status").asString()).isEqualTo("PENDING");
        assertThat(waiting.get("duplicate").get("earlier").get("payeeNameMasked").asString()).isEqualTo("Lim M***");
        assertThat(waiting.toString()).doesNotContain("Lim Mei Ling", "0123456789", "pay_earlier");
        assertThat(downstream.calls).doesNotContain("submitToHub", "reserveLimit");

        assertThat(answerWhenWaiting(id, "a-1", true)).isEqualTo(202);
        assertThat(awaitFinished(id).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.calls).containsOnlyOnce("submitToHub").doesNotContain("rejectOrder");
        // Immutable audit: who prompted, who confirmed.
        assertThat(audit(id)).containsExactly("PROMPTED:system:payment-process", "CONFIRMED:C-1001");
    }

    @Test
    void decliningEndsRejectedAndNothingIsSent() throws Exception {
        earlier();
        String id = startPayment("k-dup-no", 25_000);
        assertThat(answerWhenWaiting(id, "a-2", false)).isEqualTo(202);

        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("DUPLICATE_DECLINED");
        assertThat(downstream.calls).contains("rejectOrder").doesNotContain("submitToHub", "reserveLimit", "sign");
        assertThat(audit(id)).containsExactly("PROMPTED:system:payment-process", "DECLINED:C-1001");
    }

    @Test
    void theSameAnswerReplaysAndAnotherCustomerGetsNotFound() throws Exception {
        earlier();
        String id = startPayment("k-dup-idem", 25_000);
        assertThat(answerWhenWaiting(id, "a-3", false)).isEqualTo(202);
        assertThat(answer(id, "a-3", false, satish())).isEqualTo(200);
        assertThat(answer(id, "a-3", true, satish())).isEqualTo(422);
        assertThat(answer(id, "a-other", true, rohan())).isEqualTo(404);
        awaitFinished(id);
        assertThat(answer(id, "a-late", true, satish())).isEqualTo(409);
    }

    @Test
    void noAnswerWithinTheWindowEndsRejectedAndNothingIsSent() throws Exception {
        earlier();
        String id = startPayment("k-dup-timeout", 25_000);
        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("DUPLICATE_NOT_CONFIRMED");
        assertThat(downstream.calls).contains("rejectOrder").doesNotContain("submitToHub", "reserveLimit");
        assertThat(audit(id)).containsExactly("PROMPTED:system:payment-process", "EXPIRED:system:answer-timeout");
        // The audit is immutable: it cannot be changed or deleted, even by the service's own database user.
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.sql("UPDATE prc_duplicate_audit SET actor = 'x' WHERE payment_id = :p")
                .param("p", id).update()).hasMessageContaining("append-only");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.sql("DELETE FROM prc_duplicate_audit WHERE payment_id = :p")
                .param("p", id).update()).hasMessageContaining("append-only");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.sql("TRUNCATE prc_duplicate_audit").update())
                .hasMessageContaining("append-only");
    }

    @Test
    void noEarlierPaymentMeansNoWaitAndThePaymentIsSent() throws Exception {
        String id = startPayment("k-dup-none", 25_000);
        assertThat(awaitFinished(id).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.calls).containsOnlyOnce("submitToHub");
    }
}
