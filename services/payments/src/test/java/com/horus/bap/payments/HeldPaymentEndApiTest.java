package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.port.out.Transactions;
import com.jayway.jsonpath.JsonPath;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * #674, D-146: Satish (C-1001) pays SGD 250.00 and the payment is held for a check. Payments fixes when the hold ends, the process reads it
 * from the order, and the step that ends an undecided hold changes nothing before that end or after a decision.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false", "payments.held-payment.expiry-hours=6"})
@AutoConfigureMockMvc
class HeldPaymentEndApiTest {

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

    @TestConfiguration
    static class Security {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("tests use the jwt() post processor");
            };
        }
    }

    static final String SPEC = "api/openapi.yaml";
    static final String ORDERS = "/api/v2/payment-orders/";
    static final RequestPostProcessor SERVICE = jwt().jwt(j -> j.claim("tenant_id", "bank-a"))
            .authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.write"), new SimpleGrantedAuthority("SCOPE_svc:payments.read"));
    /** payments-bff-svc: the customer-facing scopes only. */
    static final RequestPostProcessor BFF = jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(
            new SimpleGrantedAuthority("SCOPE_svc:payments.customer.read"), new SimpleGrantedAuthority("SCOPE_svc:on-behalf"));

    /** A caller with the wide scope only, such as a customer app's client. */
    static final RequestPostProcessor APP = jwt().jwt(j -> j.claim("tenant_id", "bank-a"))
            .authorities(new SimpleGrantedAuthority("SCOPE_payments:read"));

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired OrderV2UseCase orders;
    @Autowired Transactions tx;

    @BeforeEach
    void clean() {
        jdbc.sql("TRUNCATE pay_order, pay_idempotency, pay_outbox, pay_held_payment").update();
    }

    private static String pmt(String end) {
        return "pmt_01JD00000000000000000000" + end;
    }

    private ResultActions send(String url, String key, String body) throws Exception {
        return mvc.perform(post(url).with(SERVICE).header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private void held(String id) throws Exception {
        send("/api/v2/payment-orders", "c-" + id, KillSwitchApiTest.order(id, "C-1001")).andExpect(status().isCreated());
        send(ORDERS + id + ":validate", "v-" + id, "{}").andExpect(status().isOk());
        send(ORDERS + id + ":hold-for-review", "h-" + id, "{\"reviewCaseId\":\"rc-1\"}").andExpect(status().isOk());
    }

    private ResultActions endUndecided(String id, String key) throws Exception {
        return send(ORDERS + id + ":block", key, "{\"reasonCode\":\"NOT_DECIDED_IN_TIME\",\"onlyIfHeld\":true}");
    }

    /** What an approved decision does to the order: the order's own transition, in one transaction. No HTTP route is used for it. */
    private void letGo(String id) {
        tx.inTransaction(() -> orders.transition("bank-a", id, OrderV2UseCase.Transition.of(OrderV2UseCase.Step.CLEAR_REVIEW), "corr-" + id));
    }

    private String state(String id) {
        return jdbc.sql("SELECT status FROM pay_order WHERE tenant_id = 'bank-a' AND payment_id = :p").param("p", id).query(String.class).single();
    }

    /** Moves the stored hold back, as if it had begun this long ago. */
    private void heldAgo(String id, Duration ago) {
        jdbc.sql("UPDATE pay_held_payment SET held_at = held_at - :d::interval, ends_at = ends_at - :d::interval WHERE payment_id = :p")
                .param("d", ago.toSeconds() + " seconds").param("p", id).update();
    }

    @Test
    void theHoldEndIsFixedWhenTheOrderIsHeldAndOnlyAServiceReadsIt() throws Exception {
        String id = pmt("A1");
        held(id);

        Instant heldAt = jdbc.sql("SELECT held_at FROM pay_held_payment WHERE tenant_id = 'bank-a' AND payment_id = :p").param("p", id)
                .query(Timestamp.class).single().toInstant();
        String endsAt = JsonPath.read(mvc.perform(get(ORDERS + id).with(SERVICE)).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andReturn().getResponse().getContentAsString(), "$.holdEndsAt");
        assertThat(Instant.parse(endsAt)).isEqualTo(heldAt.plus(Duration.ofHours(6)));

        mvc.perform(get(ORDERS + id).with(BFF).header("X-Customer-Id", "C-1001")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_REVIEW")).andExpect(jsonPath("$.holdEndsAt").doesNotExist());
        mvc.perform(get(ORDERS + id).with(APP)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_REVIEW")).andExpect(jsonPath("$.holdEndsAt").doesNotExist());
    }

    @Test
    void anUndecidedHoldCannotBeEndedBeforeItsEnd() throws Exception {
        String id = pmt("B1");
        held(id);
        heldAgo(id, Duration.ofHours(6).minusMinutes(1));

        endUndecided(id, "e-early").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PAYMENT_STATE_CONFLICT"));

        assertThat(state(id)).isEqualTo("PENDING_REVIEW");
    }

    @Test
    void anUndecidedHoldEndsAsTheNormalRefusalAfterItsEnd() throws Exception {
        String id = pmt("C1");
        held(id);
        heldAgo(id, Duration.ofHours(6).plusSeconds(1));

        endUndecided(id, "e-late").andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("BLOCKED")).andExpect(jsonPath("$.reasonCode").value("PAYMENT_BLOCKED"));
        endUndecided(id, "e-late").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("BLOCKED")); // a replay

        mvc.perform(get(ORDERS + id).with(SERVICE)).andExpect(jsonPath("$.holdEndsAt").doesNotExist());
    }

    @Test
    void theEndNeverUndoesADecisionThatCameFirst() throws Exception {
        String id = pmt("D1");
        held(id);
        letGo(id);
        heldAgo(id, Duration.ofHours(7));

        endUndecided(id, "e-after").andExpect(status().isConflict());

        assertThat(state(id)).isEqualTo("VALIDATED");
    }

    @Test
    void aHoldThatHasReachedItsEndCannotBeLetGo() throws Exception {
        String id = pmt("G1");
        held(id);
        heldAgo(id, Duration.ofHours(6).plusSeconds(1));

        send(ORDERS + id + ":clear-review", "r-late", "{\"reviewCaseId\":\"rc-1\"}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_STATE_CONFLICT"));
        assertThat(state(id)).isEqualTo("PENDING_REVIEW");

        endUndecided(id, "e-then").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("BLOCKED"));
    }

    @Test
    void anOrderHeldBeforeThisReleaseCountsFromItsLastChange() throws Exception {
        String id = pmt("E1");
        held(id);
        jdbc.sql("DELETE FROM pay_held_payment WHERE payment_id = :p").param("p", id).update();
        jdbc.sql("UPDATE pay_order SET updated_at = clock_timestamp() - interval '7 hours' WHERE payment_id = :p").param("p", id).update();

        endUndecided(id, "e-old").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("BLOCKED"));
    }

    /** A release and the end meet at the moment the hold ends: one of them wins, never both. The end is asked for until the hold is over. */
    @Test
    void ofAReleaseAndTheEndAtOnceExactlyOneWins() throws Exception {
        for (int round = 0; round < 6; round++) {
            String id = pmt("F" + round);
            held(id);
            jdbc.sql("UPDATE pay_held_payment SET ends_at = clock_timestamp() + interval '150 milliseconds' WHERE payment_id = :p").param("p", id).update();
            long releaseAfterMillis = 50L * round; // rounds 0 to 2 before the end, 3 at it, 4 and 5 after it
            CountDownLatch start = new CountDownLatch(1);
            Callable<Boolean> release = () -> {
                start.await();
                Thread.sleep(releaseAfterMillis);
                try {
                    letGo(id);
                    return true;
                } catch (ProblemException e) {
                    assertThat(e.status()).isEqualTo(409);
                    return false;
                }
            };
            Callable<Boolean> end = () -> {
                start.await();
                Instant giveUp = Instant.now().plusSeconds(20);
                while (Instant.now().isBefore(giveUp)) {
                    if (endUndecided(id, "e-" + id).andReturn().getResponse().getStatus() == 200) {
                        return true;
                    }
                    if (!"PENDING_REVIEW".equals(state(id))) {
                        return false;
                    }
                }
                throw new AssertionError("the hold never ended");
            };
            try (var pool = Executors.newFixedThreadPool(2)) {
                Future<Boolean> released = pool.submit(release);
                Future<Boolean> ended = pool.submit(end);
                start.countDown();
                assertThat(released.get()).isNotEqualTo(ended.get());
                assertThat(state(id)).isEqualTo(released.get() ? "VALIDATED" : "BLOCKED");
            }
        }
    }
}
