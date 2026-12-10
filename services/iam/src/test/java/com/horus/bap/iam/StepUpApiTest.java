package com.horus.bap.iam;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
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
    "horus.iam.step-up.max-challenges-per-window=4"
})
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
    void aVerifyReplayGivesAFreshTokenAndRetiresTheFirst() throws Exception {
        String challengeId = challenge("C-2006", PAYEE);
        String verifyKey = key();
        String first = verify("C-2006", challengeId, verifyKey);
        String second = verify("C-2006", challengeId, verifyKey);
        assertThat(second).isNotEqualTo(first);

        call("C-2006", "/api/v1/step-ups/" + challengeId + "/verify", "{\"proof\":\"" + CODE + "\"}", key())
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("STEP_UP_ALREADY_VERIFIED"));
        call("C-2006", "/api/v1/step-ups/consume", "{\"stepUpToken\":\"" + first + "\"," + PAYEE_CONSUME + "}", key())
            .andExpect(jsonPath("$.code").value("STEP_UP_INVALID"));
        call("C-2006", "/api/v1/step-ups/consume", "{\"stepUpToken\":\"" + second + "\"," + PAYEE_CONSUME + "}", key())
            .andExpect(status().isOk());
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

    private ResultActions call(String party, String path, String body, String key) throws Exception {
        MockHttpServletRequestBuilder req = post(path).contentType(MediaType.APPLICATION_JSON).content(body)
            .header("Idempotency-Key", key)
            .header("X-Tenant-Id", "bank-a")
            .header("X-Customer-Id", party)
            .with(jwt().jwt(j -> j.claim("tenant_id", "bank-a").subject("payments-bff-svc"))
                .authorities(new SimpleGrantedAuthority("SCOPE_svc:iam.write"), new SimpleGrantedAuthority("SCOPE_svc:on-behalf")));
        return mvc.perform(req);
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
