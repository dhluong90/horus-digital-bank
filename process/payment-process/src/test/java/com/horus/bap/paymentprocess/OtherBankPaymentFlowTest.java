package com.horus.bap.paymentprocess;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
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
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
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
 * #291: Satish Kumar (C-1001) pays S$120.00 from Everyday to Lim Mei Ling's account 0123456789 at DBS ({@code SG_FAST_ACCOUNT}).
 * The same {@code payment-order} process runs as for an internal transfer, with the real engines on PostgreSQL and payments
 * and its simulated hub stood in by {@link FakeDownstreams}: the bank code and account format are checked, the order is
 * submitted to the hub once, and the case follows the hub's answer. The type is configuration only (application.yml).
 */
@SpringBootTest(properties = {"payment-process.downstream.payments-url=http://unused", "payment-process.downstream.ledger-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=100ms", "payment-process.hub-wait.status-timeout=PT1S",
        "payment-process.hub-wait.max-queries=1", "payment-process.hub-wait.tick=PT1S",
        "payment-process.hub-wait.pending-tick=PT1S"})
@ActiveProfiles("dev")
@AutoConfigureMockMvc
class OtherBankPaymentFlowTest {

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

    /** The fake payments service, also keeping the order each payment asked for. */
    static final class RecordingDownstreams extends FakeDownstreams {
        final Map<String, OrdersV2Gateway.NewOrder> created = new ConcurrentHashMap<>();

        @Override
        public synchronized OrdersV2Gateway.Order create(String tenantId, String key, OrdersV2Gateway.NewOrder o) {
            created.putIfAbsent(o.paymentId(), o);
            return super.create(tenantId, key, o);
        }
    }

    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        RecordingDownstreams fakeDownstreams() {
            return new RecordingDownstreams();
        }

        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("tests use the jwt() post processor");
            };
        }
    }

    @Autowired MockMvc mvc;
    @Autowired RecordingDownstreams downstream;
    @Autowired ObjectMapper json;
    @Autowired CaseStore cases;
    @Autowired ProcessEngine engine;

    /** Every payment a test started; each must have finished its process before the next test resets the fakes. */
    private final Set<String> started = ConcurrentHashMap.newKeySet();

    @BeforeEach
    void reset() {
        downstream.reset();
        downstream.created.clear();
    }

    /**
     * A payment left running would keep calling the shared fakes during the next test, so its hub submission would be
     * counted there. Wait until the process of every payment this test started has ended.
     */
    @AfterEach
    void drain() {
        started.forEach(this::awaitProcessEnded);
    }

    /** Waits until the payment-order process of this payment is no longer running, read from the engine itself. */
    private void awaitProcessEnded(String paymentId) {
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "none").claim("tenant_id", "bank-a").claim("sub", "test").build();
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_PAYMENT_OPS"))));
        try {
            await("payment-order process of " + paymentId).atMost(Duration.ofSeconds(40)).pollInterval(Duration.ofMillis(100))
                    .pollInSameThread().until(() -> cases.find("bank-a", paymentId).map(PaymentCase::instanceId)
                            .map(instanceId -> !"RUNNING".equals(engine.instance(instanceId).status())).orElse(false));
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    static RequestPostProcessor satish() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1001")).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payment.start"), new SimpleGrantedAuthority("SCOPE_svc:payment.read"),
                new SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL"));
    }

    private static String toDbs(long minor, String bankCode, String accountNumber) {
        return "{\"paymentType\":\"SG_FAST_ACCOUNT\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\","
                + "\"creditorAccount\":{\"accountNumber\":\"" + accountNumber + "\",\"bankCode\":\"" + bankCode
                + "\",\"name\":\"Lim Mei Ling\"},\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":" + minor
                + "},\"remittanceInformation\":{\"unstructured\":\"Dinner\"}}";
    }

    private MvcResult start(String key, String body) throws Exception {
        MvcResult r = mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
        int status = r.getResponse().getStatus();
        if (status == 202 || status == 200) {
            started.add(json.readTree(r.getResponse().getContentAsString()).get("paymentId").asString());
        }
        return r;
    }

    private String paymentId(MvcResult accepted) throws Exception {
        assertThat(accepted.getResponse().getStatus()).isEqualTo(202);
        return json.readTree(accepted.getResponse().getContentAsString()).get("paymentId").asString();
    }

    /**
     * Waits for the whole payment-order process to end, not only for the case to leave PENDING: the case is recorded
     * as completed before the completion alert is sent, so the case status alone does not mean every call was made.
     */
    private JsonNode awaitFinished(String paymentId) throws Exception {
        awaitProcessEnded(paymentId);
        return json.readTree(mvc.perform(get("/process/v1/payments/" + paymentId).with(satish())).andReturn().getResponse()
                .getContentAsString());
    }

    @Test
    void satishPaysAnAccountAtAnotherBankAndTheHubSettlesIt() throws Exception {
        String id = paymentId(start("k-dbs-120", toDbs(12_000, "DBSSSGSG", "0123456789")));

        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(done.get("paymentType").asString()).isEqualTo("SG_FAST_ACCOUNT");
        assertThat(done.at("/creditorAccount/bankCode").asString()).isEqualTo("DBSSSGSG");
        // A case read shows the typed name and the other bank's account number masked only.
        assertThat(done.at("/creditorAccount/accountNumberMasked").asString()).isEqualTo("***6789");
        assertThat(done.at("/creditorAccount/nameMasked").asString()).isEqualTo("L*** M*** L***");
        assertThat(done.toString()).doesNotContain("0123456789", "Lim Mei Ling");
        assertThat(done.has("creditorAccountId")).isFalse();
        mvc.perform(get("/process/v1/payments/" + id).with(satish())).andExpect(openApi().isValid(SPEC));

        // The order names the other bank's account, and the hub gets it once; the other bank's account is never read here.
        OrdersV2Gateway.NewOrder order = downstream.created.get(id);
        assertThat(order.paymentType()).isEqualTo("SG_FAST_ACCOUNT");
        assertThat(order.creditorAccountNumber()).isEqualTo("0123456789");
        assertThat(order.creditorBankCode()).isEqualTo("DBSSSGSG");
        assertThat(order.creditorName()).isEqualTo("Lim Mei Ling");
        assertThat(order.amount().minorUnits()).isEqualTo(12_000);
        assertThat(downstream.calls).containsSubsequence("createOrder", "fastParticipant", "validateOrder", "reserveLimit",
                "authorise", "submitToHub", "sendAlert").containsOnlyOnce("submitToHub", "fastParticipant", "accountFacts")
                .doesNotContain("releaseLimit", "rejectOrder");
    }

    @Test
    void aRejectAtTheOtherBankEndsRejectedWithTheHubReasonAndReleasesTheLimit() throws Exception {
        downstream.hub = FakeDownstreams.Hub.REJECT_AC04;
        String id = paymentId(start("k-dbs-ac04", toDbs(12_000, "DBSSSGSG", "0123456789")));

        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("AC04");
        assertThat(downstream.calls).containsSubsequence("reserveLimit", "authorise", "submitToHub", "releaseLimit", "sendAlert")
                .containsOnlyOnce("submitToHub");
    }

    @Test
    void aLostHubAnswerIsRecoveredByAStatusQueryNeverByASecondSubmission() throws Exception {
        downstream.hub = FakeDownstreams.Hub.LOST_STATUS;
        String id = paymentId(start("k-dbs-lost", toDbs(12_000, "DBSSSGSG", "0123456789")));

        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.calls).containsSubsequence("submitToHub", "hubQuery", "sendAlert").containsOnlyOnce("submitToHub");
        assertThat(downstream.hubSubmissionsOf(id)).as("hub submissions of %s", id).isEqualTo(1);
    }

    @Test
    void aBankThatIsNotAFastParticipantIsRejectedBeforeTheHub() throws Exception {
        String id = paymentId(start("k-unknown-bank", toDbs(12_000, "NOSUCHSG", "0123456789")));

        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("BANK_CODE_INVALID");
        assertThat(downstream.calls).contains("rejectOrder").doesNotContain("reserveLimit", "submitToHub");
    }

    @Test
    void theSameKeyReturnsTheSameAnswerAndCreatesOneOrder() throws Exception {
        MvcResult first = start("k-dbs-replay", toDbs(12_000, "DBSSSGSG", "0123456789"));
        MvcResult second = start("k-dbs-replay", toDbs(12_000, "DBSSSGSG", "0123456789"));
        assertThat(second.getResponse().getStatus()).isEqualTo(200);
        assertThat(second.getResponse().getHeader("Idempotency-Replayed")).isEqualTo("true");
        assertThat(second.getResponse().getContentAsString()).isEqualTo(first.getResponse().getContentAsString());
        awaitFinished(paymentId(first));
        assertThat(downstream.calls.stream().filter("createOrder"::equals).count()).isEqualTo(1);

        // The same key for another account at the other bank is a different request.
        assertThat(start("k-dbs-replay", toDbs(12_000, "DBSSSGSG", "0123456780")).getResponse().getStatus()).isEqualTo(422);
    }

    @Test
    void anOtherBankPaymentWithoutTheAccountIsRefused() throws Exception {
        String noCreditor = "{\"paymentType\":\"SG_FAST_ACCOUNT\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\","
                + "\"creditorAccountId\":\"" + FakeDownstreams.SAVINGS + "\",\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":12000}}";
        mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", "k-no-creditor")
                        .contentType(MediaType.APPLICATION_JSON).content(noCreditor))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(openApi().isValid(SPEC));
    }

    @Test
    void aTypeThatIsNotConfiguredIsInactive() throws Exception {
        String p2p = toDbs(12_000, "DBSSSGSG", "0123456789").replace("SG_FAST_ACCOUNT", "SG_P2P");
        MvcResult r = mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", "k-p2p")
                        .contentType(MediaType.APPLICATION_JSON).content(p2p))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("PAYMENT_TYPE_INACTIVE")).andReturn();
        // The refusal does not echo what the caller sent as the type.
        assertThat(r.getResponse().getContentAsString()).doesNotContain("SG_P2P");
    }

    private static String toDbs(String accountNumber, String bankCode, String name, String remittance, String endToEndId) {
        return "{\"paymentType\":\"SG_FAST_ACCOUNT\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\","
                + "\"creditorAccount\":{\"accountNumber\":" + json(accountNumber) + ",\"bankCode\":" + json(bankCode)
                + ",\"name\":" + json(name) + "},\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":12000},"
                + "\"remittanceInformation\":{\"unstructured\":" + json(remittance) + "}"
                + (endToEndId == null ? "" : ",\"endToEndId\":" + json(endToEndId)) + "}";
    }

    private static String json(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (char ch : s.toCharArray()) {
            if (ch == '"' || ch == '\\') {
                sb.append('\\').append(ch);
            } else if (ch < 0x20) {
                sb.append(String.format("\\u%04x", (int) ch));
            } else {
                sb.append(ch);
            }
        }
        return sb.append('"').toString();
    }

    private void assertRefused(String key, String body, String field) throws Exception {
        MvcResult r = mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.violations[0].field").value("creditorAccount." + field)).andReturn();
        assertThat(r.getResponse().getContentAsString()).doesNotContain("Mallory");
    }

    @Test
    void theTypedAccountIsBoundedAndHasNoControlCharactersBeforeAnythingIsStored() throws Exception {
        String name141 = "Lim Mei Ling " + "a".repeat(128);
        assertRefused("k-name-141", toDbs("0123456789", "DBSSSGSG", name141, "Dinner", null), "name");
        assertRefused("k-name-lf", toDbs("0123456789", "DBSSSGSG", "Lim Mei Ling\nMallory", "Dinner", null), "name");
        assertRefused("k-name-cr", toDbs("0123456789", "DBSSSGSG", "Lim Mei Ling\r", "Dinner", null), "name");
        assertRefused("k-name-tab", toDbs("0123456789", "DBSSSGSG", "Lim\tMei Ling", "Dinner", null), "name");
        assertRefused("k-name-blank", toDbs("0123456789", "DBSSSGSG", "   ", "Dinner", null), "name");
        assertRefused("k-acct-35", toDbs("1".repeat(35), "DBSSSGSG", "Lim Mei Ling", "Dinner", null), "accountNumber");
        assertRefused("k-acct-dash", toDbs("012-345678-9", "DBSSSGSG", "Lim Mei Ling", "Dinner", null), "accountNumber");
        assertRefused("k-bank-12", toDbs("0123456789", "DBSSSGSGXXXX", "Lim Mei Ling", "Dinner", null), "bankCode");
        assertRefused("k-bank-lf", toDbs("0123456789", "DBSS\nSGSG", "Lim Mei Ling", "Dinner", null), "bankCode");
        assertThat(downstream.calls).doesNotContain("createOrder");

        // At the limits it is accepted: a 140-character name, a 34-character account and an 11-character bank code.
        String name140 = "Lim Mei Ling " + "a".repeat(127);
        MvcResult ok = start("k-at-limits", toDbs("1".repeat(34), "DBSSSGSGXXX", "  " + name140 + "  ", "Dinner", null));
        assertThat(ok.getResponse().getStatus()).isEqualTo(202);
    }

    @Test
    void aSeparatorInsideAFieldDoesNotMakeTwoRequestsLookTheSame() throws Exception {
        // Joined with "|", both bodies would read "...|Dinner|E2E|X|...". The second is a different request.
        MvcResult first = start("k-fingerprint", toDbs("0123456789", "DBSSSGSG", "Lim Mei Ling", "Dinner|E2E", "X"));
        assertThat(first.getResponse().getStatus()).isEqualTo(202);
        assertThat(start("k-fingerprint", toDbs("0123456789", "DBSSSGSG", "Lim Mei Ling", "Dinner", "E2E|X")).getResponse().getStatus())
                .isEqualTo(422);
        // Spaces around the typed name are removed before the fingerprint, as before storing: this is the same request.
        assertThat(start("k-fingerprint", toDbs("0123456789", "DBSSSGSG", " Lim Mei Ling ", "Dinner|E2E", "X")).getResponse().getStatus())
                .isEqualTo(200);
    }
}
