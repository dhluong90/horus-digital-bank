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
                new SimpleGrantedAuthority("SCOPE_svc:payment.start"), new SimpleGrantedAuthority("SCOPE_svc:payment.step-up"), new SimpleGrantedAuthority("SCOPE_svc:payment.read"),
                new SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL"));
    }

    static RequestPostProcessor rohan() {
        return ExchangedTokens.jwt("bank-a", "C-1002").authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payment.start"), new SimpleGrantedAuthority("SCOPE_svc:payment.step-up"), new SimpleGrantedAuthority("SCOPE_svc:payment.read"),
                new SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL"));
    }

    private static String toDbs(long minor) {
        return "{\"paymentType\":\"SG_FAST_ACCOUNT\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\","
                + "\"creditorAccount\":{\"accountNumber\":\"0123456789\",\"bankCode\":\"DBSSSGSG\",\"name\":\"Lim Mei Ling\"},"
                + "\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":" + minor + "}}";
    }

    private String startPayment(String key, long minor) throws Exception {
        return startPayment(key, minor, null);
    }

    private String startPayment(String key, long minor, String payeeId) throws Exception {
        String body = payeeId == null ? toDbs(minor) : toDbs(minor).replaceFirst("\\{", "{\"payeeId\":\"" + payeeId + "\",");
        MvcResult r = processes.track(mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn());
        assertThat(r.getResponse().getStatus()).isEqualTo(202);
        return json.readTree(r.getResponse().getContentAsString()).get("paymentId").asString();
    }

    private int sendToken(String id, String key, String token, RequestPostProcessor who) throws Exception {
        var response = mvc.perform(post("/process/v1/payments/" + id + "/step-up").with(who).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\"" + token + "\"}")).andReturn()
                .getResponse();
        if (response.getStatus() == 202) {
            assertThat(response.getHeader("Location")).isEqualTo("/process/v1/payments/" + id);
        }
        return response.getStatus();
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

    /**
     * #310: Satish pays SP Services S$45.00 with his account reference. SG_BILL is not listed in pay-step-up, so it fails closed and
     * asks for step-up; once he confirms, the order is sent. The order names the biller, and the reference is held sealed in the case
     * only while it is open: not in a process variable, not in a case read, and gone when the payment completes.
     */
    @Test
    void satishPaysABillerAndTheReferenceStaysOutOfTheEngineState() throws Exception {
        String body = "{\"paymentType\":\"SG_BILL\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\","
                + "\"billerCode\":\"SP-SERVICES\",\"billReference\":\"8812345678\","
                + "\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":4500}}";
        MvcResult r = processes.track(mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", "k-bill")
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn());
        assertThat(r.getResponse().getStatus()).isEqualTo(202);
        String id = json.readTree(r.getResponse().getContentAsString()).get("paymentId").asString();

        assertThat(sendTokenWhenWaiting(id, "t-bill", "sut_valid_faceid")).isEqualTo(202);
        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(done.toString()).doesNotContain("8812345678");
        var order = downstream.orders.get(id);
        assertThat(order.billerCode()).isEqualTo("SP-SERVICES");
        assertThat(order.billReference()).isEqualTo("8812345678");
        assertThat(order.creditorAccountNumber()).isNull();
        java.util.List<String> holding = new java.util.ArrayList<>();
        for (String t : jdbc.sql("select table_name from information_schema.tables where table_schema = 'payment_process' "
                + "and table_type = 'BASE TABLE'").query(String.class).list()) {
            long n = jdbc.sql("select count(*) from payment_process.\"" + t + "\" x where x::text like '%8812345678%'")
                    .query(Long.class).single();
            if (n > 0) {
                holding.add(t);
            }
        }
        // the case sealed it while open and deleted it when the payment completed (#310): no table of the schema holds it now
        assertThat(holding).isEmpty();
        assertThat(downstream.calls).containsSubsequence("createOrder", "biller", "validateOrder", "reserveLimit", "requestAuthorisation",
                "sign", "authorise", "submitToHub");
        // A bill payment that names an account too is refused before anything starts
        String mixed = body.replace("\"billerCode\"", "\"creditorAccountId\":\"" + FakeDownstreams.SAVINGS + "\",\"billerCode\"");
        assertThat(mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", "k-bill-mixed")
                .contentType(MediaType.APPLICATION_JSON).content(mixed)).andReturn().getResponse().getStatus()).isEqualTo(422);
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

    /** ADR-0011: the exchanged token carries no step-up claim and the start reads none. A token that claims a strong sign-in changes nothing. */
    @Test
    void aTokenClaimingAStrongSignInDoesNotSkipTheStepUpOfS1000() throws Exception {
        RequestPostProcessor claimsStrongSignIn = request -> ExchangedTokens.jwt("bank-a", "C-1001",
                        j -> j.claim("acr", "2").claim("amr", java.util.List.of("pwd", "otp")).claim("auth_time", java.time.Instant.now().getEpochSecond()))
                .authorities(new SimpleGrantedAuthority("SCOPE_svc:payment.start"), new SimpleGrantedAuthority("SCOPE_svc:payment.read"),
                        new SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL")).postProcessRequest(request);
        MvcResult r = processes.track(mvc.perform(post("/process/v1/payments").with(claimsStrongSignIn).header("Idempotency-Key", "k-acr")
                .contentType(MediaType.APPLICATION_JSON).content(toDbs(100_000))).andReturn());
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(202);
        String id = json.readTree(r.getResponse().getContentAsString()).get("paymentId").asString();
        await("order " + id + " in PENDING_AUTH").atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(100))
                .until(() -> downstream.calls.contains("requestAuthorisation"));

        JsonNode waiting = json.readTree(mvc.perform(get("/process/v1/payments/" + id).with(satish())).andReturn().getResponse().getContentAsString());
        assertThat(waiting.get("status").asString()).isEqualTo("PENDING_AUTH");
        assertThat(sendTokenWhenWaiting(id, "t-acr", "sut_valid_faceid")).isEqualTo(202);
        assertThat(awaitFinished(id).get("status").asString()).isEqualTo("COMPLETED");
    }

    @Test
    void whileSatishIsAskedToConfirmTheCaseReadsPendingAuthAndAfterTheSignItEndsCompleted() throws Exception {
        String id = startPayment("k-1000-state", 100_000);
        await("order " + id + " in PENDING_AUTH").atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(100))
                .until(() -> downstream.calls.contains("requestAuthorisation"));

        JsonNode waiting = json.readTree(mvc.perform(get("/process/v1/payments/" + id).with(satish())).andReturn().getResponse()
                .getContentAsString());
        assertThat(waiting.get("status").asString()).isEqualTo("PENDING_AUTH");
        // S$1,000.00 asks for step-up only, with the one generic reason (#301); the answer names no threshold or rule.
        assertThat(waiting.get("authentication").get("kind").asString()).isEqualTo("STEP_UP");
        assertThat(waiting.get("authentication").get("reasonCode").asString()).isEqualTo("CONFIRMATION_REQUIRED");
        assertThat(waiting.get("authentication").size()).isEqualTo(2);

        assertThat(sendTokenWhenWaiting(id, "t-state", "sut_valid_faceid")).isEqualTo(202);
        assertThat(awaitFinished(id).get("status").asString()).isEqualTo("COMPLETED");
    }

    /** #301: Satish pays S$3,000.00 to Lim Mei Ling at DBS. The case asks for signing and shows the amount and masked payee that are signed. */
    @Test
    void aPaymentOfS3000AsksForSigningOverTheAmountAndPayeeAndEndsCompletedOnceSigned() throws Exception {
        String id = startPayment("k-3000-sign", 300_000);
        await("order " + id + " in PENDING_AUTH").atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(100))
                .until(() -> downstream.calls.contains("requestAuthorisation"));

        JsonNode waiting = json.readTree(mvc.perform(get("/process/v1/payments/" + id).with(satish())).andReturn().getResponse()
                .getContentAsString());
        assertThat(waiting.get("status").asString()).isEqualTo("PENDING_AUTH");
        assertThat(waiting.get("authentication").get("kind").asString()).isEqualTo("SIGNING");
        assertThat(waiting.get("authentication").get("reasonCode").asString()).isEqualTo("CONFIRMATION_REQUIRED");
        assertThat(waiting.get("instructedAmount").get("amountMinor").asLong()).isEqualTo(300_000);
        assertThat(waiting.toString()).doesNotContain("Lim Mei Ling", "0123456789");

        assertThat(sendTokenWhenWaiting(id, "t-3000", "sut_valid_faceid")).isEqualTo(202);
        assertThat(awaitFinished(id).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.calls).containsOnlyOnce("sign").doesNotContain("expire", "releaseLimit", "rejectOrder");
    }

    @Test
    void aFirstPaymentOfS30ToAJustAddedPayeeWaitsInPendingAuthAndAfterTheSignEndsCompleted() throws Exception {
        String payee = "pye_01JD0000000000000000000001";
        downstream.newPayees.add(payee);
        String id = startPayment("k-new-payee", 3_000, payee);
        await("order " + id + " in PENDING_AUTH").atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(100))
                .until(() -> downstream.calls.contains("requestAuthorisation"));

        JsonNode waiting = json.readTree(mvc.perform(get("/process/v1/payments/" + id).with(satish())).andReturn().getResponse()
                .getContentAsString());
        assertThat(waiting.get("status").asString()).isEqualTo("PENDING_AUTH");

        assertThat(sendTokenWhenWaiting(id, "t-new-payee", "sut_valid_faceid")).isEqualTo(202);
        assertThat(awaitFinished(id).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.calls).doesNotContain("rejectOrder");
    }

    @Test
    void aPayeeOwnedByAnotherCustomerCountsAsNewSoTheStepUpIsRequired() throws Exception {
        String payee = "pye_01JD0000000000000000000002"; // established, but it is C-2002's payee, not the payer's
        downstream.payeeOwners.put(payee, "C-2002");
        String id = startPayment("k-foreign-payee", 3_000, payee);
        await("order " + id + " in PENDING_AUTH").atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(100))
                .until(() -> downstream.calls.contains("requestAuthorisation"));

        assertThat(sendTokenWhenWaiting(id, "t-foreign-payee", "sut_valid_faceid")).isEqualTo(202);
        assertThat(awaitFinished(id).get("status").asString()).isEqualTo("COMPLETED");
    }

    /** The saved payee is an established one, but the money goes to another account or another PayNow number. */
    @Test
    void anEstablishedPayeeNamedForAnotherDestinationIsAskedToConfirm() throws Exception {
        downstream.payeeAccounts.put(FakeDownstreams.SAVED_PAYEE, java.util.List.of("9876543210", "DBSSSGSG"));
        String account = startPayment("k-other-account", 1, FakeDownstreams.SAVED_PAYEE);
        assertThat(sendTokenWhenWaiting(account, "t-other-account", "sut_valid_faceid")).isEqualTo(202);
        assertThat(awaitFinished(account).get("status").asString()).isEqualTo("COMPLETED");

        downstream.savedProxyValue = "+6598765432";
        String body = "{\"paymentType\":\"SG_P2P\",\"payeeId\":\"" + FakeDownstreams.SAVED_PAYNOW_PAYEE + "\",\"debtorAccountId\":\""
                + FakeDownstreams.EVERYDAY + "\",\"proxyLookupId\":\"pxl_01JZ9K3Q7M8T3V5R4N6P2B1CFB\","
                + "\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":1}}";
        MvcResult r = processes.track(mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", "k-other-number")
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn());
        String payNow = json.readTree(r.getResponse().getContentAsString()).get("paymentId").asString();
        assertThat(sendTokenWhenWaiting(payNow, "t-other-number", "sut_valid_faceid")).isEqualTo(202);
        assertThat(awaitFinished(payNow).get("status").asString()).isEqualTo("COMPLETED");
    }

    @Test
    void aS30PaymentToAnEstablishedPayeeIsNotAskedToStepUp() throws Exception {
        String id = startPayment("k-old-payee", 3_000, "pye_01JD0000000000000000000002");

        assertThat(awaitFinished(id).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.calls).doesNotContain("requestAuthorisation", "sign", "expire");
    }

    @Test
    void aPaymentBelowTheThresholdIsNeverAskedToStepUp() throws Exception {
        String id = startPayment("k-999", 99_900, FakeDownstreams.SAVED_PAYEE);

        assertThat(awaitFinished(id).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.sendChecks).as("a payment that never waited is not checked twice").isEmpty();
        assertThat(downstream.calls).doesNotContain("requestAuthorisation", "sign", "expire");
    }

    /** D-122: a payee that is not saved is new each time, whatever the amount and however it is paid. */
    @Test
    void oneCentToAPayeeThatIsNotSavedAsksForTheCodeEachTime() throws Exception {
        String payNow = "{\"paymentType\":\"SG_P2P\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY
                + "\",\"proxyLookupId\":\"pxl_01JZ9K3Q7M8T3V5R4N6P2B1CFB\",\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":1}}";
        int n = 0;
        for (String body : java.util.List.of(toDbs(1), toDbs(1), payNow)) {
            downstream.calls.clear();
            String key = "k-cent-" + n++;
            MvcResult r = processes.track(mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", key)
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn());
            String id = json.readTree(r.getResponse().getContentAsString()).get("paymentId").asString();
            assertThat(sendTokenWhenWaiting(id, "t-" + key, "sut_valid_faceid")).isEqualTo(202);
            assertThat(awaitFinished(id).get("status").asString()).isEqualTo("COMPLETED");
        }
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
        // A refusal is not stored as the answer to the key: the same key is judged again (409), never replayed as 200.
        assertThat(sendToken(id, "t-late", "sut_valid_late", satish())).isEqualTo(409);
    }

    @Test
    void theSameKeyWithAnotherTokenIsAMismatchEvenWhenTheTwoTokensWouldCollideAsJavaHashes() throws Exception {
        String id = startPayment("k-1000-collide", 100_000);
        // "Aa" and "BB" have the same String.hashCode(); the fingerprint must still tell them apart.
        assertThat(sendTokenWhenWaiting(id, "t-same", "sut_wrong_Aa")).isEqualTo(202);
        assertThat(sendToken(id, "t-same", "sut_wrong_BB", satish())).isEqualTo(422);
        assertThat(sendToken(id, "t-same", "sut_wrong_Aa", satish())).isEqualTo(200); // the same request is a replay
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

        MvcResult foreign = mvc.perform(post("/process/v1/payments/" + id + "/step-up").with(rohan()).header("Idempotency-Key", "t-rohan")
                .contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\"sut_valid_rohan\"}")).andReturn();
        MvcResult unknown = mvc.perform(post("/process/v1/payments/pmt_unknown/step-up").with(rohan()).header("Idempotency-Key", "t-none")
                .contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\"sut_valid_rohan\"}")).andReturn();
        assertThat(foreign.getResponse().getStatus()).isEqualTo(404);
        // Not yours looks exactly like not there: same status, code and wording, whatever the id.
        assertThat(foreign.getResponse().getContentAsString().replace(id, "ID").replaceAll("\"(traceId|correlationId|instance)\":\"[^\"]*\"", ""))
                .isEqualTo(unknown.getResponse().getContentAsString().replace("pmt_unknown", "ID").replaceAll("\"(traceId|correlationId|instance)\":\"[^\"]*\"", ""));
        assertThat(downstream.signedWith).isEmpty();
    }

    @Test
    void aValueThatIsNotAStepUpTokenIsRefusedBeforeTheProcessIsTold() throws Exception {
        String id = startPayment("k-1000-junk", 100_000);
        await("pending").atMost(Duration.ofSeconds(20)).until(() -> downstream.calls.contains("requestAuthorisation"));

        assertThat(sendToken(id, "t-junk", "not-a-token", satish())).isEqualTo(422);
        assertThat(downstream.signedWith).isEmpty();
    }

    @Test
    void theWaitEndsAtTheOrdersOwnDeadlineWhenThatIsEarlierThanTheWindow() throws Exception {
        downstream.validUntilIn = Duration.ofSeconds(2); // the window is 8 s: the first beat (5 s) must already expire it
        String id = startPayment("k-1000-deadline", 100_000);

        JsonNode done = awaitFinished(id);
        assertThat(done.get("reasonCode").asString()).isEqualTo("FX_QUOTE_EXPIRED"); // the order's own end is the end of its rate
        assertThat(Duration.between(downstream.requestedAt, downstream.expiredAt)).isLessThan(Duration.ofSeconds(8));
    }

    @Test
    void ifPaymentsAlreadyExpiredTheOrderTheProcessEndsAsExpiredAndDoesNotParkIt() throws Exception {
        downstream.movedBeforeExpire = "EXPIRED";
        String id = startPayment("k-1000-pay-expired", 100_000);

        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("STEP_UP_EXPIRED");
        assertThat(downstream.calls).doesNotContain("repairStub", "submitToHub", "authorise");
    }

    @Test
    void ifPaymentsAlreadySignedTheOrderTheProcessCarriesOnAsSigned() throws Exception {
        downstream.movedBeforeExpire = "VALIDATED"; // signed in payments: PENDING_AUTH to VALIDATED with the authorisation
        String id = startPayment("k-1000-pay-signed", 100_000);

        assertThat(awaitFinished(id).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.calls).containsSubsequence("expire", "authorise", "submitToHub").doesNotContain("releaseLimit");
    }

    @Test
    void afterThreeRefusedTokensTheOrderExpiresAndAFourthTokenFindsNothingWaiting() throws Exception {
        String id = startPayment("k-1000-guess", 100_000);

        for (int i = 1; i <= 3; i++) {
            int before = downstream.signedWith.size();
            assertThat(sendTokenWhenWaiting(id, "t-guess-" + i, "sut_wrong_" + i)).isEqualTo(202);
            await("refused token " + i + " tried").atMost(Duration.ofSeconds(10)).until(() -> downstream.signedWith.size() > before);
        }

        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("STEP_UP_ATTEMPTS_EXCEEDED");
        assertThat(downstream.calls).containsSubsequence("sign", "sign", "sign", "expire", "releaseLimit");
        assertThat(sendToken(id, "t-guess-4", "sut_valid_late", satish())).isEqualTo(409);
        assertThat(downstream.signedWith).hasSize(3);
    }

    /** Every table of the process schema, as text, that mentions the marker. */
    private java.util.List<String> tablesHolding(String marker) {
        java.util.List<String> hits = new java.util.ArrayList<>();
        for (String t : jdbc.sql("select table_name from information_schema.tables where table_schema = 'payment_process' "
                + "and table_type = 'BASE TABLE'").query(String.class).list()) {
            long n = jdbc.sql("select count(*) from payment_process.\"" + t + "\" x where x::text like :m").param("m", "%" + marker + "%")
                    .query(Long.class).single();
            if (n > 0) {
                hits.add(t);
            }
        }
        return hits;
    }

    @Test
    void theTokenIsNotInTheEngineOrCaseTablesOnceTheSignWasAnswered() throws Exception {
        String id = startPayment("k-1000-at-rest", 100_000);
        assertThat(sendTokenWhenWaiting(id, "t-rest-bad", "sut_wrong_atrest")).isEqualTo(202);
        await("refused").atMost(Duration.ofSeconds(10)).until(() -> downstream.calls.contains("sign"));
        // The refused token is gone while the order still waits.
        await("cleared after a refusal").atMost(Duration.ofSeconds(10)).untilAsserted(
                () -> assertThat(tablesHolding("sut_wrong_atrest")).isEmpty());

        assertThat(sendTokenWhenWaiting(id, "t-rest-ok", "sut_valid_atrest")).isEqualTo(202);
        assertThat(awaitFinished(id).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(tablesHolding("sut_valid_atrest")).isEmpty();
    }

    /** Retention (#301): an insert deletes requirement rows older than the retention window and keeps the recent ones. */
    @Test
    void aNewRequirementDeletesRowsOlderThanTheRetentionWindow() {
        var old = java.sql.Timestamp.from(java.time.Instant.now().minus(Duration.ofDays(400)));
        jdbc.sql("INSERT INTO prc_step_up_requirement (tenant_id, payment_id, auth_kind, reason_code, created_at) VALUES ('t-ret', 'old', 'SIGNING', 'CONFIRMATION_REQUIRED', :c)")
                .param("c", old).update();
        jdbc.sql("INSERT INTO prc_step_up_requirement (tenant_id, payment_id, auth_kind, reason_code, created_at) VALUES ('t-ret', 'recent', 'STEP_UP', 'CONFIRMATION_REQUIRED', now())").update();
        requirements.open("t-ret", "new", new com.horus.bap.paymentprocess.application.port.out.StepUpRequirements.Requirement("SIGNING", "CONFIRMATION_REQUIRED"),
                java.time.Instant.now().plusSeconds(300));
        assertThat(requirements.find("t-ret", "old")).isEmpty();
        assertThat(requirements.find("t-ret", "recent")).isPresent();
        assertThat(requirements.find("t-ret", "new")).isPresent();
    }
}
