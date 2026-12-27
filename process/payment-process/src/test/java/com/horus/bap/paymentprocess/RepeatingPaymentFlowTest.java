package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway;
import com.horus.bap.paymentprocess.application.port.out.StandingInstructions;
import com.horus.bap.paymentprocess.application.service.OccurrenceStarter;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.HttpClientErrorException;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

/**
 * #312: Satish Kumar (C-1001) pays Tan Mei Ling S$500.00 rent on the first of each month. The first payment is the one he made; the second
 * is started on its day with nobody signed in, by the event of payments or by the sweep. These tests run the real process engine and
 * PostgreSQL, and a payments that checks the date of a later payment as the real one does.
 */
@SpringBootTest(properties = {"payment-process.downstream.payments-url=http://unused", "payment-process.downstream.ledger-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=100ms"})
@ActiveProfiles("dev")
class RepeatingPaymentFlowTest {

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

    static final String PLAN = "sti_01JD0000000000000000000001";
    static final LocalDate DUE = LocalDate.parse("2027-02-01");

    /** Payments as it answers a later payment: 422 unless the order names the plan's own date; the order is made for today, not scheduled. */
    static class PaymentsWithPlans extends FakeDownstreams {
        @Override
        public synchronized OrdersV2Gateway.Order create(String tenantId, String key, OrdersV2Gateway.NewOrder o) {
            if (o.schedule() == null || o.schedule().occurrence() == null) {
                return super.create(tenantId, key, o);
            }
            if (!DUE.equals(o.schedule().executionDate())) {
                throw HttpClientErrorException.create(HttpStatus.UNPROCESSABLE_ENTITY, "Payment does not match its plan", new HttpHeaders(),
                        "{\"code\":\"OCCURRENCE_MISMATCH\"}".getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
            }
            super.create(tenantId, key, o);
            activate(o.paymentId());
            return get(tenantId, o.paymentId());
        }
    }

    /** The plan as payments stores it. */
    static class Plans implements StandingInstructions {
        volatile Instruction plan = rent();
        final List<String> missed = new java.util.concurrent.CopyOnWriteArrayList<>();

        static Instruction rent() {
            return new Instruction(PLAN, "C-1001", "SG_FAST_ACCOUNT", "ACTIVE", FakeDownstreams.EVERYDAY, Money.ofMinor("SGD", 50_000),
                    Map.of("kind", "ACCOUNT", "accountNumber", "0123456789", "bankCode", "DBSSSGSG", "name", "Tan Mei Ling"), "Rent");
        }

        @Override
        public Optional<Instruction> find(String tenantId, String instructionId, String partyId) {
            return "bank-a".equals(tenantId) && PLAN.equals(instructionId) && plan.partyId().equals(partyId) ? Optional.of(plan) : Optional.empty();
        }

        @Override
        public Optional<String> billReference(String tenantId, String instructionId, String partyId) {
            return Optional.empty();
        }

        @Override
        public void reportMissed(String tenantId, String instructionId, String partyId, int occurrence, String reason) {
            missed.add(occurrence + ":" + reason);
        }
    }

    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        FakeDownstreams fakeDownstreams() {
            return new PaymentsWithPlans();
        }

        @Bean
        @Primary
        Plans plans() {
            return new Plans();
        }

        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("nobody signs in here");
            };
        }
    }

    @Autowired FakeDownstreams downstream;
    @Autowired Plans plans;
    @Autowired ObjectMapper json;
    @Autowired CaseStore cases;
    @Autowired ProcessEngine engine;
    @Autowired OccurrenceStarter starter;
    @Autowired JdbcClient jdbc;

    private PaymentProcessDrain processes;

    @BeforeEach
    void reset() {
        SecurityContextHolder.clearContext();
        downstream.reset();
        plans.plan = Plans.rent();
        plans.missed.clear();
        jdbc.sql("DELETE FROM prc_occurrence_start").update();
        processes = new PaymentProcessDrain(cases, engine, json);
    }

    @AfterEach
    void nobodyStaysSignedIn() {
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    private static String due(int occurrence) {
        return "{\"specversion\":\"1.0\",\"id\":\"evt-" + occurrence + "\",\"type\":\"payments.standing-instruction.occurrence-due.v1\","
                + "\"tenantid\":\"bank-a\",\"data\":{\"instructionId\":\"" + PLAN + "\",\"partyId\":\"C-1001\",\"occurrence\":" + occurrence + "}}";
    }

    /** What a crash after the claim leaves behind: the claim, older than the lease, and no payment. */
    private void diedAfterClaiming(int occurrence) {
        jdbc.sql("INSERT INTO prc_occurrence_start (tenant_id, instruction_id, occurrence, party_id, claimed_at)"
                + " VALUES ('bank-a', ?, ?, 'C-1001', now() - interval '10 minutes')").params(PLAN, occurrence).update();
    }

    private String paymentOf(int occurrence) {
        return jdbc.sql("SELECT payment_id FROM prc_occurrence_start WHERE instruction_id = ? AND occurrence = ?").params(PLAN, occurrence)
                .query(String.class).optional().orElse(null);
    }

    private void isPaidOnce(int occurrence) {
        String id = paymentOf(occurrence);
        assertThat(id).as("payment of occurrence %s", occurrence).startsWith("pmt_");
        processes.awaitEnded(id);
        assertThat(cases.find("bank-a", id).orElseThrow().status().name()).isEqualTo("COMPLETED");
        assertThat(downstream.calls.stream().filter("submitToHub"::equals)).hasSize(1);
        assertThat(downstream.orders.get(id).amount()).isEqualTo(Money.ofMinor("SGD", 50_000));
    }

    @Test
    void theSecondPaymentIsSentWhenTheEventSaysItsDayCame() {
        assertThat(starter.handleMessage(due(2))).isEqualTo(OccurrenceStarter.Result.STARTED);
        isPaidOnce(2);
    }

    @Test
    void theSecondPaymentIsSentByTheSweepAfterTheServiceStoppedBetweenTheClaimAndTheStart() {
        diedAfterClaiming(3);
        assertThat(starter.recover(10)).isEqualTo(1);
        isPaidOnce(3);
    }

    @Test
    void theEventAndTheSweepAtTheSameMomentMakeOnePayment() throws Exception {
        diedAfterClaiming(4);
        CountDownLatch go = new CountDownLatch(1);
        List<Callable<Object>> both = List.of(() -> starter.handleMessage(due(4)), () -> starter.recover(10),
                () -> starter.handleMessage(due(4)), () -> starter.recover(10));
        try (var pool = Executors.newFixedThreadPool(both.size())) {
            var running = new ArrayList<java.util.concurrent.Future<Object>>();
            for (Callable<Object> one : both) {
                running.add(pool.submit(() -> {
                    go.await();
                    return one.call();
                }));
            }
            go.countDown();
            for (var f : running) {
                f.get();
            }
        }
        isPaidOnce(4);
    }

    /** The customer skipped payment 5: payments never announces it and the plan goes on with payment 6. */
    @Test
    void afterASkippedPaymentTheNextOneIsSent() {
        assertThat(starter.handleMessage(due(6))).isEqualTo(OccurrenceStarter.Result.STARTED);
        isPaidOnce(6);
        assertThat(paymentOf(5)).isNull();
    }

    /** Proof only: with somebody signed in the process starts, so what payments answers to the order can be seen. */
    @Test
    void withSomebodySignedInTheSecondPaymentIsSent() {
        var jwt = org.springframework.security.oauth2.jwt.Jwt.withTokenValue("t").header("alg", "none").claim("tenant_id", "bank-a")
                .claim("sub", "test").claim("customer_id", "C-1001").build();
        SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken(jwt,
                        List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL"))));
        try {
            assertThat(starter.handleMessage(due(7))).isEqualTo(OccurrenceStarter.Result.STARTED);
        } finally {
            SecurityContextHolder.clearContext();
        }
        isPaidOnce(7);
    }
}
