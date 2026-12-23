package com.horus.bap.iam;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.iam.config.SimulatorGuard;
import com.jayway.jsonpath.JsonPath;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Customer step-up (#372, gap G5) on a real PostgreSQL. Satish (C-1001) and others step up to add a payee or sign a
 * payment order; the payments-bff service token acts on their behalf. Each test uses its own party so the rate limit of
 * one test does not touch another.
 */
@SpringBootTest(properties = {
    "horus.events.relay-enabled=false",
    "spring.kafka.admin.fail-fast=false",
    "spring.kafka.admin.auto-create=false",
    "horus.iam.step-up.simulated.code=246810",
    "horus.iam.step-up.max-attempts=3",
    "horus.iam.step-up.max-challenges-per-window=4",
    "horus.iam.step-up.binding-key=test-binding-key-test-binding-key-0001"
})
@ActiveProfiles(SimulatorGuard.PROFILE)
@AutoConfigureMockMvc
class StepUpApiTest {

    private static final String SPEC = "api/openapi.yaml";
    private static final String CODE = "246810";
    private static final String PAYEE = "{\"action\":\"PAYEE_ADD\",\"method\":\"PASSKEY\",\"binding\":{\"payeeType\":\"ACCOUNT\",\"payeeRef\":\"DBSSSGSG:0123456789\"}}";
    private static final String PAYEE_CONSUME = "\"action\":\"PAYEE_ADD\",\"binding\":{\"payeeRef\":\"DBSSSGSG:0123456789\",\"payeeType\":\"ACCOUNT\"}";
    private static final String ORDER_SGD_100 = "\"action\":\"PAYMENT_ORDER_SIGN\",\"binding\":{\"paymentId\":\"pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA\","
            + "\"debtorAccountId\":\"acc_01JZ0000000000000000000001\",\"creditorRef\":\"DBSSSGSG:0123456789\",\"currency\":\"SGD\",\"amountMinor\":\"10000\"}";
    private static final String ORDER_SGD_1000 = ORDER_SGD_100.replace("\"10000\"", "\"100000\"");

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void db(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=iam");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
        r.add("spring.flyway.locations", () -> "classpath:db/migration,classpath:db/seed");
    }

    /** A clock the tests move forward to pass the challenge and token windows. */
    static final class MovableClock extends Clock {
        private final AtomicReference<Instant> now = new AtomicReference<>(Instant.now());

        void advance(Duration d) {
            now.updateAndGet(i -> i.plus(d));
        }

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
            return now.get();
        }
    }

    @TestConfiguration
    static class TestBeans {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("tests use jwt() post processor");
            };
        }

        @Bean
        @Primary
        MovableClock movableClock() {
            return new MovableClock();
        }
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private MovableClock clock;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private io.micrometer.core.instrument.MeterRegistry meters;

    @Test
    void satishAddsAPayeeWithOneVerifiedStepUpThatWorksOnce() throws Exception {
        String challengeId = challenge("C-1001", PAYEE);

        call("C-1001", "/api/v1/step-ups/" + challengeId + "/verify", "{\"proof\":\"111111\"}", key())
            .andExpect(status().isUnprocessableEntity())
            .andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.code").value("STEP_UP_PROOF_INVALID"))
            .andExpect(jsonPath("$.detail").value("That did not match. Attempts left: 2."));

        String token = verify("C-1001", challengeId, key());

        String consumeKey = key();
        String body = "{\"stepUpToken\":\"" + token + "\"," + PAYEE_CONSUME + "}";
        call("C-1001", "/api/v1/step-ups/consume", body, consumeKey)
            .andExpect(status().isOk())
            .andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.authorisationRef").value(challengeId))
            .andExpect(jsonPath("$.authMethod").value("PASSKEY"));

        call("C-1001", "/api/v1/step-ups/consume", body, consumeKey)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.authorisationRef").value(challengeId));

        call("C-1001", "/api/v1/step-ups/consume", body, key())
            .andExpect(status().isUnprocessableEntity())
            .andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.code").value("STEP_UP_INVALID"));

        assertThat(outcomes(challengeId)).containsExactly("ISSUED", "VERIFY_FAILED", "VERIFIED", "CONSUMED", "CONSUME_REFUSED");
        assertThat(reasons(challengeId)).contains("ALREADY_CONSUMED");
    }

    @Test
    void aStepUpForSgd100CannotSignSgd1000AndIsBurnedAfterTheTry() throws Exception {
        String challengeId = challenge("C-2002", "{" + ORDER_SGD_100 + "}");
        String token = verify("C-2002", challengeId, key());

        call("C-2002", "/api/v1/step-ups/consume", "{\"stepUpToken\":\"" + token + "\"," + ORDER_SGD_1000 + "}", key())
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("STEP_UP_INVALID"));

        call("C-2002", "/api/v1/step-ups/consume", "{\"stepUpToken\":\"" + token + "\"," + ORDER_SGD_100 + "}", key())
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("STEP_UP_INVALID"));

        call("C-2002", "/api/v1/step-ups/consume", "{\"stepUpToken\":\"" + token + "\"," + PAYEE_CONSUME + "}", key())
            .andExpect(status().isUnprocessableEntity());

        assertThat(reasons(challengeId)).containsExactly("BINDING_MISMATCH", "NOT_VERIFIED_REVOKED", "ACTION_MISMATCH");
    }

    @Test
    void anotherCustomerCanNeitherVerifyNorUseIt() throws Exception {
        String challengeId = challenge("C-2003", PAYEE);
        call("C-1002", "/api/v1/step-ups/" + challengeId + "/verify", "{\"proof\":\"" + CODE + "\"}", key())
            .andExpect(status().isNotFound())
            .andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.code").value("STEP_UP_NOT_FOUND"));

        String token = verify("C-2003", challengeId, key());
        call("C-1002", "/api/v1/step-ups/consume", "{\"stepUpToken\":\"" + token + "\"," + PAYEE_CONSUME + "}", key())
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("STEP_UP_INVALID"));

        call("C-2003", "/api/v1/step-ups/consume", "{\"stepUpToken\":\"" + token + "\"," + PAYEE_CONSUME + "}", key())
            .andExpect(status().isUnprocessableEntity());
        assertThat(reasons(challengeId)).containsExactly("PARTY_MISMATCH", "NOT_VERIFIED_REVOKED");
    }

    @Test
    void theThirdWrongProofLocksTheChallenge() throws Exception {
        String challengeId = challenge("C-2004", PAYEE);
        for (int i = 0; i < 2; i++) {
            call("C-2004", "/api/v1/step-ups/" + challengeId + "/verify", "{\"proof\":\"000000\"}", key())
                .andExpect(jsonPath("$.code").value("STEP_UP_PROOF_INVALID"));
        }
        call("C-2004", "/api/v1/step-ups/" + challengeId + "/verify", "{\"proof\":\"000000\"}", key())
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("STEP_UP_LOCKED"));
        call("C-2004", "/api/v1/step-ups/" + challengeId + "/verify", "{\"proof\":\"" + CODE + "\"}", key())
            .andExpect(jsonPath("$.code").value("STEP_UP_LOCKED"));
        assertThat(outcomes(challengeId)).containsExactly("ISSUED", "VERIFY_FAILED", "VERIFY_FAILED", "LOCKED");
    }

    @Test
    void anExpiredChallengeOrTokenIsRefused() throws Exception {
        String late = challenge("C-2005", PAYEE);
        clock.advance(Duration.ofMinutes(3).plusSeconds(1));
        call("C-2005", "/api/v1/step-ups/" + late + "/verify", "{\"proof\":\"" + CODE + "\"}", key())
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("STEP_UP_EXPIRED"));

        String challengeId = challenge("C-2005", PAYEE);
        String token = verify("C-2005", challengeId, key());
        clock.advance(Duration.ofMinutes(2).plusSeconds(1));
        call("C-2005", "/api/v1/step-ups/consume", "{\"stepUpToken\":\"" + token + "\"," + PAYEE_CONSUME + "}", key())
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("STEP_UP_INVALID"));
        assertThat(reasons(challengeId)).containsExactly("TOKEN_EXPIRED");
    }

    @Test
    void aVerifyReplayMintsNoTokenWithoutAProof() throws Exception {
        String challengeId = challenge("C-2006", PAYEE);
        String verifyKey = key();
        String first = verify("C-2006", challengeId, verifyKey);

        call("C-2006", "/api/v1/step-ups/" + challengeId + "/verify", "{\"proof\":\"" + CODE + "\"}", verifyKey)
            .andExpect(status().isConflict())
            .andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.code").value("STEP_UP_ALREADY_VERIFIED"))
            .andExpect(jsonPath("$.stepUpToken").doesNotExist());
        call("C-2006", "/api/v1/step-ups/" + challengeId + "/verify", "{\"proof\":\"000000\"}", key())
            .andExpect(status().isConflict());
        call("C-2006", "/api/v1/step-ups/consume", "{\"stepUpToken\":\"" + first + "\"," + PAYEE_CONSUME + "}", key())
            .andExpect(status().isOk());
        assertThat(outcomes(challengeId)).containsExactly("ISSUED", "VERIFIED", "CONSUMED");
    }

    @Test
    void aChallengeReplayStartsNothingNewAndAReusedKeyIsRefused() throws Exception {
        String k = key();
        String id = JsonPath.read(call("C-2007", "/api/v1/step-ups", PAYEE, k).andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString(), "$.challengeId");
        call("C-2007", "/api/v1/step-ups", PAYEE, k)
            .andExpect(status().isOk())
            .andExpect(header().string("Idempotency-Replayed", "true"))
            .andExpect(jsonPath("$.challengeId").value(id));
        call("C-2007", "/api/v1/step-ups", "{" + ORDER_SGD_100 + "}", k)
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSE_MISMATCH"));
        assertThat(outcomes(id)).containsExactly("ISSUED");
    }

    @Test
    void theFifthChallengeInTheWindowIsRateLimited() throws Exception {
        for (int i = 0; i < 4; i++) {
            challenge("C-2008", PAYEE);
        }
        call("C-2008", "/api/v1/step-ups", PAYEE, key())
            .andExpect(status().isTooManyRequests())
            .andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.code").value("STEP_UP_RATE_LIMITED"));
    }

    @Test
    void acceptsAMoneyLockUnlockStepUp() throws Exception {
        call("C-2090", "/api/v1/step-ups", "{\"action\":\"MONEY_LOCK_UNLOCK\",\"method\":\"PASSKEY\",\"binding\":{\"lockId\":\"lck_1\",\"accountId\":\"acc_1\",\"currency\":\"SGD\",\"amountMinor\":\"500000\"}}", key())
            .andExpect(status().isCreated());
    }

    @Test
    void refusesUnofferedActionsBadBindingsAndMissingScope() throws Exception {
        call("C-2009", "/api/v1/step-ups", "{\"action\":\"CARD_FREEZE\",\"binding\":{\"cardId\":\"crd_1\"}}", key())
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("STEP_UP_ACTION_UNSUPPORTED"));
        call("C-2009", "/api/v1/step-ups", "{\"action\":\"PAYEE_ADD\",\"binding\":{}}", key())
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(post("/api/v1/step-ups").contentType(MediaType.APPLICATION_JSON).content(PAYEE).header("Idempotency-Key", key())
                .with(jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(new SimpleGrantedAuthority("SCOPE_svc:iam.read"))))
            .andExpect(status().isForbidden());
    }

    @Test
    void theChannelBffTokenCannotConsume() throws Exception {
        String challengeId = challenge("C-2011", PAYEE);
        String token = verify("C-2011", challengeId, key());
        mvc.perform(post("/api/v1/step-ups/consume").contentType(MediaType.APPLICATION_JSON)
                .content("{\"stepUpToken\":\"" + token + "\"," + PAYEE_CONSUME + "}")
                .header("Idempotency-Key", key()).header("X-Tenant-Id", "bank-a").header("X-Customer-Id", "C-2011")
                .with(bff()))
            .andExpect(status().isForbidden());
        call("C-2011", "/api/v1/step-ups/consume", "{\"stepUpToken\":\"" + token + "\"," + PAYEE_CONSUME + "}", key())
            .andExpect(status().isOk());
    }

    @Test
    void twentyParallelStartsGiveExactlyTheFourAllowed() throws Exception {
        List<Integer> statuses = parallel(20, i -> call("C-2012", "/api/v1/step-ups", PAYEE, key()).andReturn().getResponse().getStatus());
        assertThat(statuses.stream().filter(s -> s == 201).count()).isEqualTo(4);
        assertThat(statuses.stream().filter(s -> s == 429).count()).isEqualTo(16);
        assertThat(jdbc.sql("SELECT count(*) FROM iam_step_up_challenge WHERE tenant_id = 'bank-a' AND party_id = 'C-2012'")
            .query(Long.class).single()).isEqualTo(4);
    }

    @Test
    void parallelWrongProofsNeverExceedTheAttemptBudget() throws Exception {
        String challengeId = challenge("C-2013", PAYEE);
        List<String> codes = parallel(12, i -> JsonPath.read(call("C-2013", "/api/v1/step-ups/" + challengeId + "/verify",
            "{\"proof\":\"00000" + (i % 10) + "\"}", key()).andReturn().getResponse().getContentAsString(), "$.code"));
        assertThat(codes.stream().filter("STEP_UP_PROOF_INVALID"::equals).count()).isEqualTo(2);
        assertThat(codes.stream().filter("STEP_UP_LOCKED"::equals).count()).isEqualTo(10);
        assertThat(jdbc.sql("SELECT attempts FROM iam_step_up_challenge WHERE tenant_id = 'bank-a' AND challenge_id = ?")
            .param(challengeId).query(Integer.class).single()).isEqualTo(3);
        assertThat(outcomes(challengeId)).containsExactly("ISSUED", "VERIFY_FAILED", "VERIFY_FAILED", "LOCKED");
    }

    @Test
    void parallelRightProofsMintOneTokenAndParallelUsesConsumeItOnce() throws Exception {
        String challengeId = challenge("C-2014", PAYEE);
        List<Integer> verifies = parallel(10, i -> call("C-2014", "/api/v1/step-ups/" + challengeId + "/verify",
            "{\"proof\":\"" + CODE + "\"}", key()).andReturn().getResponse().getStatus());
        assertThat(verifies.stream().filter(s -> s == 200).count()).isEqualTo(1);
        assertThat(verifies.stream().filter(s -> s == 409).count()).isEqualTo(9);

        String other = challenge("C-2015", PAYEE);
        String token = verify("C-2015", other, key());
        String body = "{\"stepUpToken\":\"" + token + "\"," + PAYEE_CONSUME + "}";
        List<Integer> uses = parallel(10, i -> call("C-2015", "/api/v1/step-ups/consume", body, key()).andReturn().getResponse().getStatus());
        assertThat(uses.stream().filter(s -> s == 200).count()).isEqualTo(1);
        assertThat(uses.stream().filter(s -> s == 422).count()).isEqualTo(9);
        assertThat(outcomes(other).stream().filter("CONSUMED"::equals).count()).isEqualTo(1);
    }

    @Test
    void aCustomerWithThreeLockedChallengesCannotStartAFourth() throws Exception {
        for (int c = 0; c < 3; c++) {
            String challengeId = challenge("C-2016", PAYEE);
            for (int i = 0; i < 3; i++) {
                call("C-2016", "/api/v1/step-ups/" + challengeId + "/verify", "{\"proof\":\"000000\"}", key());
            }
        }
        call("C-2016", "/api/v1/step-ups", PAYEE, key())
            .andExpect(status().isLocked())
            .andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.code").value("STEP_UP_CUSTOMER_LOCKED"));
        assertThat(jdbc.sql("SELECT count(*) FROM iam_step_up_audit WHERE tenant_id = 'bank-a' AND party_id = 'C-2016' "
            + "AND outcome = 'CUSTOMER_LOCKED'").query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM iam_outbox WHERE event_key = 'bank-a:C-2016' AND event_type = 'iam.step-up.refused.v1'")
            .query(Long.class).single()).isEqualTo(1);

        clock.advance(Duration.ofHours(24).plusSeconds(1));
        challenge("C-2016", PAYEE);
    }

    @Test
    void aLockoutExpiresTheCustomersOtherPendingChallenges() throws Exception {
        String open = challenge("C-2030", PAYEE);
        for (int c = 0; c < 3; c++) {
            String challengeId = challenge("C-2030", PAYEE);
            for (int i = 0; i < 3; i++) {
                call("C-2030", "/api/v1/step-ups/" + challengeId + "/verify", "{\"proof\":\"000000\"}", key());
            }
        }
        assertThat(jdbc.sql("SELECT status FROM iam_step_up_challenge WHERE tenant_id = 'bank-a' AND challenge_id = ?")
            .param(open).query(String.class).single()).isEqualTo("EXPIRED");
        call("C-2030", "/api/v1/step-ups/" + open + "/verify", "{\"proof\":\"" + CODE + "\"}", key())
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("STEP_UP_EXPIRED"));
    }

    @Test
    void aLoopOfRefusedStartsWritesOneAuditRowPerWindowAndCountsTheRest() throws Exception {
        for (int c = 0; c < 3; c++) {
            String challengeId = challenge("C-2031", PAYEE);
            for (int i = 0; i < 3; i++) {
                call("C-2031", "/api/v1/step-ups/" + challengeId + "/verify", "{\"proof\":\"000000\"}", key());
            }
        }
        double before = counter();
        for (int i = 0; i < 20; i++) {
            call("C-2031", "/api/v1/step-ups", PAYEE, key()).andExpect(status().isLocked());
        }
        assertThat(refusedStartRows("C-2031")).isEqualTo(1);
        assertThat(counter() - before).isEqualTo(19.0);
        assertThat(jdbc.sql("SELECT count(*) FROM iam_outbox WHERE event_key = 'bank-a:C-2031' AND event_type = 'iam.step-up.refused.v1'")
            .query(Long.class).single()).isEqualTo(1L);

        clock.advance(Duration.ofMinutes(16));
        call("C-2031", "/api/v1/step-ups", PAYEE, key()).andExpect(status().isLocked());
        assertThat(refusedStartRows("C-2031")).isEqualTo(2);
    }

    @Test
    void anEmptyOrNullBodyOnTheChallengeStartIsA400NotA500() throws Exception {
        call("C-2032", "/api/v1/step-ups", "null", key()).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
        call("C-2032", "/api/v1/step-ups", "", key()).andExpect(status().isBadRequest());
        call("C-2032", "/api/v1/step-ups", "{}", key()).andExpect(status().isUnprocessableEntity());
    }

    @Test
    void anOrderSignChallengeShowingAnotherAmountThanTheSignedFactsIsRefused() throws Exception {
        String shown = ORDER_SGD_100.replace("\"binding\"", "\"display\":{\"amount\":{\"currency\":\"SGD\",\"amountMinor\":1000000},"
            + "\"payee\":\"DBS ****6789\"},\"binding\"");
        call("C-2033", "/api/v1/step-ups", "{" + shown + "}", key())
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("STEP_UP_DISPLAY_MISMATCH"));
        String currency = ORDER_SGD_100.replace("\"binding\"", "\"display\":{\"amount\":{\"currency\":\"USD\",\"amountMinor\":10000}},\"binding\"");
        call("C-2033", "/api/v1/step-ups", "{" + currency + "}", key()).andExpect(status().isUnprocessableEntity());
        String same = ORDER_SGD_100.replace("\"binding\"", "\"display\":{\"amount\":{\"currency\":\"SGD\",\"amountMinor\":10000}},\"binding\"");
        call("C-2033", "/api/v1/step-ups", "{" + same + "}", key()).andExpect(status().isCreated());
        call("C-2033", "/api/v1/step-ups", "{" + ORDER_SGD_100 + "}", key()).andExpect(status().isCreated());
    }

    @Test
    void aMandateApproveOrLimitRaiseShowingAnotherLimitThanTheSignedFactsIsRefused() throws Exception {
        for (String action : new String[] {"MANDATE_APPROVE", "MANDATE_LIMIT_RAISE"}) {
            String facts = "\"binding\":{\"mandateId\":\"MND-1\",\"currency\":\"SGD\",\"amountMinor\":\"30000\"}";
            String shown = "\"display\":{\"amount\":{\"currency\":\"SGD\",\"amountMinor\":3000000}},";
            call("C-2034", "/api/v1/step-ups", "{\"action\":\"" + action + "\",\"method\":\"PASSKEY\"," + shown + facts + "}", key())
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("STEP_UP_DISPLAY_MISMATCH"));
            String same = "\"display\":{\"amount\":{\"currency\":\"SGD\",\"amountMinor\":30000}},";
            call("C-2034", "/api/v1/step-ups", "{\"action\":\"" + action + "\",\"method\":\"PASSKEY\"," + same + facts + "}", key())
                .andExpect(status().isCreated());
        }
    }

    private long refusedStartRows(String party) {
        return jdbc.sql("SELECT count(*) FROM iam_step_up_audit WHERE tenant_id = 'bank-a' AND party_id = ? AND outcome = 'CUSTOMER_LOCKED'")
            .param(party).query(Long.class).single();
    }

    private double counter() {
        var c = meters.find("iam.step-up.refused-starts.not-audited").counter();
        return c == null ? 0.0 : c.count();
    }

    @Test
    void theAuditTrailHoldsNoSecretAndCannotBeChanged() throws Exception {
        String challengeId = challenge("C-2010", PAYEE);
        call("C-2010", "/api/v1/step-ups/" + challengeId + "/verify", "{\"proof\":\"999999\"}", key());
        String token = verify("C-2010", challengeId, key());
        call("C-2010", "/api/v1/step-ups/consume", "{\"stepUpToken\":\"" + token + "\"," + PAYEE_CONSUME + "}", key())
            .andExpect(status().isOk());

        List<String> audit = jdbc.sql("SELECT concat_ws('|', challenge_id, party_id, action, method, outcome, reason, actor, correlation_id) "
                + "FROM iam_step_up_audit WHERE tenant_id = 'bank-a' AND challenge_id = ?").param(challengeId).query(String.class).list();
        List<String> events = jdbc.sql("SELECT payload::text FROM iam_outbox WHERE event_key = ?").param("bank-a:" + challengeId)
                .query(String.class).list();
        assertThat(audit).hasSize(4);
        assertThat(events).hasSize(4);
        for (String row : concat(audit, events)) {
            assertThat(row).doesNotContain(CODE, "999999", token, "0123456789", "DBSSSGSG");
        }
        String stored = jdbc.sql("SELECT concat_ws('|', binding_hash, token_hash, verifier_state) FROM iam_step_up_challenge "
                + "WHERE tenant_id = 'bank-a' AND challenge_id = ?").param(challengeId).query(String.class).single();
        assertThat(stored).doesNotContain(token, CODE, "0123456789");

        assertThatThrownBy(() -> jdbc.sql("UPDATE iam_step_up_audit SET reason = 'x' WHERE challenge_id = ?").param(challengeId).update())
            .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM iam_step_up_audit WHERE challenge_id = ?").param(challengeId).update())
            .hasMessageContaining("append-only");
    }

    private String challenge(String party, String body) throws Exception {
        String json = call(party, "/api/v1/step-ups", body, key())
            .andExpect(status().isCreated())
            .andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.status").value("PENDING"))
            .andReturn().getResponse().getContentAsString();
        return JsonPath.read(json, "$.challengeId");
    }

    private String verify(String party, String challengeId, String key) throws Exception {
        String json = call(party, "/api/v1/step-ups/" + challengeId + "/verify", "{\"proof\":\"" + CODE + "\"}", key)
            .andExpect(status().isOk())
            .andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.status").value("VERIFIED"))
            .andReturn().getResponse().getContentAsString();
        return JsonPath.read(json, "$.stepUpToken");
    }

    /** The channel BFF starts and verifies; the acting service (payments-svc) consumes with its own scope. */
    private ResultActions call(String party, String path, String body, String key) throws Exception {
        MockHttpServletRequestBuilder req = post(path).contentType(MediaType.APPLICATION_JSON).content(body)
            .header("Idempotency-Key", key)
            .header("X-Tenant-Id", "bank-a")
            .header("X-Customer-Id", party)
            .with(path.endsWith("/consume") ? actingService() : bff());
        return mvc.perform(req);
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor bff() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").subject("payments-bff-svc"))
            .authorities(new SimpleGrantedAuthority("SCOPE_svc:iam.write"), new SimpleGrantedAuthority("SCOPE_svc:on-behalf"));
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor actingService() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").subject("payments-svc"))
            .authorities(new SimpleGrantedAuthority("SCOPE_svc:iam.step-up.consume"), new SimpleGrantedAuthority("SCOPE_svc:on-behalf"));
    }

    interface Call<T> {
        T run(int i) throws Exception;
    }

    /** Runs n calls released together, so they race on the same customer, challenge or token. */
    private static <T> List<T> parallel(int n, Call<T> call) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<T>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < n; i++) {
                int index = i;
                futures.add(pool.submit((Callable<T>) () -> {
                    start.await();
                    return call.run(index);
                }));
            }
            start.countDown();
            List<T> out = new java.util.ArrayList<>();
            for (Future<T> f : futures) {
                out.add(f.get());
            }
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    private List<String> outcomes(String challengeId) {
        return jdbc.sql("SELECT outcome FROM iam_step_up_audit WHERE tenant_id = 'bank-a' AND challenge_id = ? ORDER BY occurred_at, audit_id")
            .param(challengeId).query(String.class).list();
    }

    private List<String> reasons(String challengeId) {
        return jdbc.sql("SELECT reason FROM iam_step_up_audit WHERE tenant_id = 'bank-a' AND challenge_id = ? AND outcome = 'CONSUME_REFUSED' "
                + "ORDER BY occurred_at, audit_id").param(challengeId).query(String.class).list();
    }

    private static List<String> concat(List<String> a, List<String> b) {
        return java.util.stream.Stream.concat(a.stream(), b.stream()).toList();
    }

    private static String key() {
        return UUID.randomUUID().toString();
    }
}
