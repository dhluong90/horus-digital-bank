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
 * #409: Satish Kumar (C-1001) pays S$1,000.00 to Lim Mei Ling at DBS (SG_FAST_ACCOUNT). The pay-step-up rule set requires
 * step-up from S$1,000, so the order waits in PENDING_AUTH. With Face ID he confirms and the order is signed and sent; if he
 * waits past the window (two seconds here) the order expires and the limit is released. The process never calls iam: it hands
 * the token to payments (stood in by {@link FakeDownstreams}).
 */
@SpringBootTest(properties = {"payment-process.downstream.payments-url=http://unused", "payment-process.downstream.ledger-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=100ms", "payment-process.hub-wait.status-timeout=PT1S",
        "payment-process.hub-wait.max-queries=1", "payment-process.hub-wait.tick=PT1S",
        "payment-process.hub-wait.pending-tick=PT1S", "payment-process.step-up.timeout=PT8S"})
@ActiveProfiles("dev")
@AutoConfigureMockMvc
class StepUpWaitFlowTest {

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
        processes = new PaymentProcessDrain(cases, engine, json);
    }

    @AfterEach
    void drain() {
        processes.drain();
    }

    static RequestPostProcessor satish() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1001")).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payment.start"), new SimpleGrantedAuthority("SCOPE_svc:payment.read"),
                new SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL"));
    }

    static RequestPostProcessor rohan() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1002")).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payment.start"), new SimpleGrantedAuthority("SCOPE_svc:payment.read"),
                new SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL"));
    }

    private static String toDbs(long minor) {
        return "{\"paymentType\":\"SG_FAST_ACCOUNT\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\","
                + "\"creditorAccount\":{\"accountNumber\":\"0123456789\",\"bankCode\":\"DBSSSGSG\",\"name\":\"Lim Mei Ling\"},"
                + "\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":" + minor + "}}";
    }

    private String startPayment(String key, long minor) throws Exception {
        MvcResult r = processes.track(mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(toDbs(minor))).andReturn());
        assertThat(r.getResponse().getStatus()).isEqualTo(202);
        return json.readTree(r.getResponse().getContentAsString()).get("paymentId").asString();
    }

    private int sendToken(String id, String key, String token, RequestPostProcessor who) throws Exception {
        return mvc.perform(post("/process/v1/payments/" + id + "/step-up").with(who).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\"" + token + "\"}")).andReturn()
                .getResponse().getStatus();
    }

    /** The token can be delivered only while the process waits for it; the engine arms the wait a moment after PENDING_AUTH. */
    private int sendTokenWhenWaiting(String id, String key, String token) throws Exception {
        await("order " + id + " in PENDING_AUTH").atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(100))
                .until(() -> downstream.calls.contains("requestAuthorisation"));
        int[] status = new int[1];
        await("token delivered").atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(200)).until(() -> {
            status[0] = sendToken(id, key, token, satish());
            return status[0] != 409;
        });
        return status[0];
    }

    private JsonNode awaitFinished(String id) throws Exception {
        processes.awaitEnded(id);
        return json.readTree(mvc.perform(get("/process/v1/payments/" + id).with(satish())).andReturn().getResponse().getContentAsString());
    }

    @Test
    void satishConfirmsS1000WithFaceIdAndThePaymentIsSent() throws Exception {
        String id = startPayment("k-1000-ok", 100_000);

        assertThat(sendTokenWhenWaiting(id, "t-1", "sut_valid_faceid")).isEqualTo(202);

        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.calls).containsSubsequence("validateOrder", "reserveLimit", "requestAuthorisation", "sign",
                "authorise", "submitToHub", "sendAlert").containsOnlyOnce("submitToHub", "sign")
                .doesNotContain("expire", "releaseLimit", "rejectOrder");
        assertThat(downstream.signedWith).containsExactly("sut_valid_faceid");
    }

    @Test
    void aPaymentBelowTheThresholdIsNeverAskedToStepUp() throws Exception {
        String id = startPayment("k-999", 99_900);

        assertThat(awaitFinished(id).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.calls).doesNotContain("requestAuthorisation", "sign", "expire");
    }

    @Test
    void ifSatishWaitsTooLongTheOrderExpiresAndTheLimitIsReleased() throws Exception {
        String id = startPayment("k-1000-late", 100_000);

        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("STEP_UP_EXPIRED");
        assertThat(downstream.calls).containsSubsequence("requestAuthorisation", "expire", "releaseLimit", "sendAlert")
                .doesNotContain("sign", "submitToHub", "authorise");
        // The window passed: a late token finds nothing waiting.
        assertThat(sendToken(id, "t-late", "sut_valid_late", satish())).isEqualTo(409);
    }

    @Test
    void aTokenIamRefusesLeavesTheOrderPendingAndTheNextTokenSigns() throws Exception {
        String id = startPayment("k-1000-retry", 100_000);

        assertThat(sendTokenWhenWaiting(id, "t-bad", "sut_other_amount")).isEqualTo(202);
        await("first token refused").atMost(Duration.ofSeconds(10)).until(() -> downstream.calls.contains("sign"));
        assertThat(sendTokenWhenWaiting(id, "t-good", "sut_valid_second")).isEqualTo(202);

        assertThat(awaitFinished(id).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.signedWith).containsExactly("sut_other_amount", "sut_valid_second");
        assertThat(downstream.calls).doesNotContain("expire");
    }

    @Test
    void whenPaymentsCannotReachIamTheSignIsRetriedAndNothingIsLost() throws Exception {
        downstream.iamDown = true;
        String id = startPayment("k-1000-503", 100_000);

        assertThat(sendTokenWhenWaiting(id, "t-503", "sut_valid_retry")).isEqualTo(202);
        await("sign tried").atMost(Duration.ofSeconds(10)).until(() -> downstream.signedWith.size() >= 1);
        downstream.iamDown = false;

        assertThat(awaitFinished(id).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.calls).containsOnlyOnce("submitToHub");
    }

    @Test
    void anotherCustomerCannotSendATokenForSatishsPayment() throws Exception {
        String id = startPayment("k-1000-rohan", 100_000);
        await("pending").atMost(Duration.ofSeconds(20)).until(() -> downstream.calls.contains("requestAuthorisation"));

        assertThat(sendToken(id, "t-rohan", "sut_valid_rohan", rohan())).isEqualTo(404);
        assertThat(downstream.signedWith).isEmpty();
    }

    @Test
    void aValueThatIsNotAStepUpTokenIsRefusedBeforeTheProcessIsTold() throws Exception {
        String id = startPayment("k-1000-junk", 100_000);
        await("pending").atMost(Duration.ofSeconds(20)).until(() -> downstream.calls.contains("requestAuthorisation"));

        assertThat(sendToken(id, "t-junk", "not-a-token", satish())).isEqualTo(422);
        assertThat(downstream.signedWith).isEmpty();
    }
}
