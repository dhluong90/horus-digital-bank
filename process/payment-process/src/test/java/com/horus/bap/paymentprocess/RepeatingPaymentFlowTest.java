package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doThrow;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.port.out.OccurrenceStarts;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway;
import com.horus.bap.paymentprocess.application.port.out.ProcessLauncher;
import com.horus.bap.paymentprocess.application.port.out.StandingInstructions;
import com.horus.bap.paymentprocess.application.service.OccurrenceStarter;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

/**
 * #312: Satish Kumar (C-1001) pays Tan Mei Ling S$500.00 rent on the first of each month. The first payment is the one he made; the second
 * is started on its day with nobody signed in, by the event of payments or by the sweep. These tests run the real process engine and
 * PostgreSQL, and a payments that checks the date of a later payment as the real one does. The new-device rule is on, as in every bank
 * profile (D-140): it was applied when the plan was made, and no device is present here (D-122).
 */
@SpringBootTest(properties = {"payment-process.downstream.payments-url=http://unused", "payment-process.downstream.ledger-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=100ms", "payment-process.new-device.enabled=true"})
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
        /** The payment payments has stored as missed: it refuses the order for it, as {@code RestOrdersV2Gateway} reads that answer. */
        volatile int storedAsMissed;
        /** The refusal payments gives every payment of the plan, or null. */
        volatile String refusal;

        @Override
        public synchronized OrdersV2Gateway.Order create(String tenantId, String key, OrdersV2Gateway.NewOrder o) {
            if (o.schedule() == null || o.schedule().occurrence() == null) {
                return super.create(tenantId, key, o);
            }
            if (!DUE.equals(o.schedule().executionDate())) {
                return refused(o, "OCCURRENCE_MISMATCH");
            }
            if (refusal != null) {
                return refused(o, refusal);
            }
            if (o.schedule().occurrence() == storedAsMissed) {
                return refused(o, "OCCURRENCE_REPORTED_MISSED");
            }
            super.create(tenantId, key, o);
            activate(o.paymentId());
            return get(tenantId, o.paymentId());
        }

        private static OrdersV2Gateway.Order refused(OrdersV2Gateway.NewOrder o, String code) {
            return new OrdersV2Gateway.Order(o.paymentId(), "REFUSED", false, null, null, code, code, null, null);
        }
    }

    /** The plan as payments stores it. */
    static class Plans implements StandingInstructions {
        volatile String debtor;
        /** The payment announced last. */
        volatile int announced;
        /** The service stops right after payments stored the report, so it never marks the payment as not paid. */
        volatile boolean diesAfterTheReport;
        final List<String> missed = new java.util.concurrent.CopyOnWriteArrayList<>();

        @Override
        public Optional<Instruction> find(String tenantId, String instructionId, String partyId, int occurrence) {
            if (!"bank-a".equals(tenantId) || !PLAN.equals(instructionId) || !"C-1001".equals(partyId)) {
                return Optional.empty();
            }
            return Optional.of(new Instruction(PLAN, "C-1001", "SG_FAST_ACCOUNT", "ACTIVE", debtor, Money.ofMinor("SGD", 50_000),
                    Map.of("kind", "ACCOUNT", "accountNumber", "0123456789", "bankCode", "DBSSSGSG", "name", "Tan Mei Ling"), "Rent",
                    occurrence > announced ? null : new LastDue(occurrence, DUE, missed.stream().noneMatch(m -> m.startsWith(occurrence + ":")))));
        }

        @Override
        public Optional<String> billReference(String tenantId, String instructionId, String partyId) {
            return Optional.empty();
        }

        @Override
        public void reportMissed(String tenantId, String instructionId, String partyId, int occurrence, String reason) {
            if (missed.stream().noneMatch(m -> m.startsWith(occurrence + ":"))) { // payments stores and tells once
                missed.add(occurrence + ":" + reason);
            }
            if (diesAfterTheReport) {
                throw new IllegalStateException("the service stopped");
            }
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
    @Autowired OccurrenceStarts starts;
    @Autowired JdbcClient jdbc;
    @MockitoSpyBean ProcessLauncher launcher;

    private PaymentProcessDrain processes;

    @BeforeEach
    void reset() {
        SecurityContextHolder.clearContext();
        downstream.reset();
        plans.debtor = FakeDownstreams.EVERYDAY;
        plans.missed.clear();
        plans.diesAfterTheReport = false;
        ((PaymentsWithPlans) downstream).storedAsMissed = 0;
        ((PaymentsWithPlans) downstream).refusal = null;
        jdbc.sql("DELETE FROM prc_occurrence_start").update();
        processes = new PaymentProcessDrain(cases, engine, json);
    }

    @AfterEach
    void nobodyStaysSignedIn() {
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    private String due(int occurrence) {
        plans.announced = occurrence;
        return "{\"specversion\":\"1.0\",\"id\":\"evt-" + occurrence + "\",\"type\":\"payments.standing-instruction.occurrence-due.v1\","
                + "\"tenantid\":\"bank-a\",\"data\":{\"instructionId\":\"" + PLAN + "\",\"partyId\":\"C-1001\",\"occurrence\":" + occurrence + "}}";
    }

    /** What a crash after the claim leaves behind: the claim, older than the lease, and no payment. */
    private void diedAfterClaiming(int occurrence) {
        plans.announced = occurrence;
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
        // Its payee is not saved: the approval given when the plan was made is used, and nobody is asked again (#762).
        assertThat(downstream.calls).doesNotContain("requestAuthorisation", "sign");
        // The engine's own record says who started it: the service, not the customer.
        assertThat(jdbc.sql("SELECT h.actor_id FROM pre_history h JOIN pre_instance i ON i.tenant_id = h.tenant_id AND i.id = h.instance_id"
                        + " WHERE h.tenant_id = 'bank-a' AND i.business_key = ? AND h.event_type = 'INSTANCE_STARTED'"
                        + " AND i.parent_instance_id IS NULL").param(paymentOf(2)).query(String.class).list())
                .containsExactly("payment-process-plan-start");
    }

    /**
     * A daily plan: Saturday's, Sunday's and Monday's payments were all announced on Monday while this service was away for a few minutes.
     * Two copies of it come back at the same time. Each payment is sent, and sent once.
     */
    @Test
    void threePaymentsOfOneMondayAreEachSentOnceByTwoCopiesAfterAStop() throws Exception {
        for (int n = 11; n <= 13; n++) {
            diedAfterClaiming(n);
        }
        CountDownLatch go = new CountDownLatch(1);
        try (var copies = Executors.newFixedThreadPool(2)) {
            var running = new ArrayList<java.util.concurrent.Future<Integer>>();
            for (int copy = 0; copy < 2; copy++) {
                running.add(copies.submit(() -> {
                    go.await();
                    return starter.recover(10);
                }));
            }
            go.countDown();
            for (var f : running) {
                f.get();
            }
        }
        for (int n = 11; n <= 13; n++) {
            String id = paymentOf(n);
            assertThat(id).as("payment of occurrence %s", n).startsWith("pmt_");
            processes.awaitEnded(id);
            assertThat(cases.find("bank-a", id).orElseThrow().status().name()).isEqualTo("COMPLETED");
        }
        assertThat(downstream.calls.stream().filter("submitToHub"::equals)).hasSize(3);
        assertThat(plans.missed).isEmpty();
    }

    /** The start of payment 14 failed, and before it was tried again the customer skipped 15, so the plan already stands at 16. */
    @Test
    void aStartThatFailedIsStillMadeAfterTheCustomerSkippedTheNextPayment() {
        doThrow(new IllegalStateException("the engine is down")).doCallRealMethod().when(launcher).start(any(), any(), anyBoolean());
        assertThatThrownBy(() -> starter.handleMessage(due(14))).isInstanceOf(IllegalStateException.class);
        plans.announced = 16;
        jdbc.sql("UPDATE prc_occurrence_start SET claimed_at = now() - interval '10 minutes'").update();
        assertThat(starter.recover(10)).isEqualTo(1);
        isPaidOnce(14);
        assertThat(plans.missed).isEmpty();
    }

    @Test
    void aLaterPaymentIsNotAskedAboutThoughTheCustomerJustPaidTheSame() {
        downstream.duplicateOf = new com.horus.bap.paymentprocess.application.port.out.DuplicateLookup.Earlier("pay_earlier", "SG_FAST_ACCOUNT",
                Money.ofMinor("SGD", 50_000), "Tan M***", java.time.Instant.now().minusSeconds(120));
        assertThat(starter.handleMessage(due(7))).isEqualTo(OccurrenceStarter.Result.STARTED);
        isPaidOnce(7);
        String id = paymentOf(7);
        assertThat(jdbc.sql("SELECT count(*) FROM prc_duplicate_audit WHERE payment_id = ?").param(id).query(Integer.class).single()).isZero();
        assertThat(downstream.calls).contains("validateOrder", "reserveLimit");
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

    /** The bank closed the account since: no case, no process, reported once, and nothing is left to try for ever. */
    @Test
    void aStartTheBankRefusesIsReportedAsMissedAndLeavesNothingBehind() {
        plans.debtor = "100-999999-9";
        assertThat(starter.handleMessage(due(8))).isEqualTo(OccurrenceStarter.Result.SKIPPED);
        assertThat(plans.missed).containsExactly("8:ACCOUNT_NOT_OWNED");
        assertThat(paymentOf(8)).isEqualTo("-");
        assertThat(starts.unstarted()).isEmpty();
        assertThat(downstream.calls).doesNotContain("createOrder");
    }

    /** #740: stopped between the report and its own mark. When it is back the account is open again, but the customer was told: nothing is paid. */
    @Test
    void aPaymentReportedAsMissedIsNotPaidAfterARestart() {
        plans.debtor = "100-999999-9";
        plans.diesAfterTheReport = true;
        assertThatThrownBy(() -> starter.handleMessage(due(17))).isInstanceOf(IllegalStateException.class);
        assertThat(paymentOf(17)).isNull();

        plans.debtor = FakeDownstreams.EVERYDAY;
        plans.diesAfterTheReport = false;
        jdbc.sql("UPDATE prc_occurrence_start SET claimed_at = now() - interval '10 minutes'").update();
        assertThat(starter.recover(10)).isEqualTo(1);
        assertThat(paymentOf(17)).isEqualTo("-");
        assertThat(plans.missed).containsExactly("17:ACCOUNT_NOT_OWNED");
        assertThat(downstream.calls).doesNotContain("createOrder", "submitToHub");
    }

    /** Another copy reported it after this one had read that it can be paid: payments refuses the order, and the case ends by itself. */
    @Test
    void aPaymentReportedAsMissedAfterItsProcessStartedEndsRejected() {
        ((PaymentsWithPlans) downstream).storedAsMissed = 18;
        assertThat(starter.handleMessage(due(18))).isEqualTo(OccurrenceStarter.Result.STARTED);
        String id = paymentOf(18);
        processes.awaitEnded(id);
        assertThat(cases.find("bank-a", id).orElseThrow().status().name()).isEqualTo("REJECTED");
        assertThat(cases.find("bank-a", id).orElseThrow().reasonCode()).isEqualTo("OCCURRENCE_REPORTED_MISSED");
        assertThat(downstream.calls).doesNotContain("reserveLimit", "submitToHub");
    }

    /** #740: payments refuses the payment for good. The case ends, nobody repairs it, and the customer is told that nothing was sent. */
    @ParameterizedTest
    @ValueSource(strings = {"OCCURRENCE_MISMATCH", "APPROVAL_MISSING"})
    void aPaymentOfThePlanThatPaymentsRefusesEndsRejectedAndTheCustomerIsTold(String code) {
        ((PaymentsWithPlans) downstream).refusal = code;
        int occurrence = "APPROVAL_MISSING".equals(code) ? 20 : 19;
        assertThat(starter.handleMessage(due(occurrence))).isEqualTo(OccurrenceStarter.Result.STARTED);
        String id = paymentOf(occurrence);
        processes.awaitEnded(id);
        assertThat(cases.find("bank-a", id).orElseThrow().status().name()).isEqualTo("REJECTED");
        assertThat(cases.find("bank-a", id).orElseThrow().reasonCode()).isEqualTo(code);
        assertThat(downstream.calls).doesNotContain("reserveLimit", "submitToHub");
        assertThat(downstream.alerts).singleElement()
                .satisfies(a -> assertThat(a.message()).isEqualTo("Your payment was not completed and no funds were deducted."));
    }

    /** The engine cannot start the process: the case is rolled back with it, the occurrence counts as not started, and the sweep pays it. */
    @Test
    void aStartThatFailsLeavesNoCaseAndIsCountedUntilTheSweepMakesIt() {
        doThrow(new IllegalStateException("the engine is down")).doCallRealMethod().when(launcher).start(any(), any(), anyBoolean());
        long before = caseCount();
        assertThatThrownBy(() -> starter.handleMessage(due(9))).isInstanceOf(IllegalStateException.class);
        assertThat(caseCount()).isEqualTo(before);
        assertThat(paymentOf(9)).isNull();
        assertThat(starts.unstarted()).containsEntry("bank-a", 1);
        jdbc.sql("UPDATE prc_occurrence_start SET claimed_at = now() - interval '10 minutes'").update();
        assertThat(starter.recover(10)).isEqualTo(1);
        isPaidOnce(9);
        assertThat(starts.unstarted()).isEmpty();
    }

    private long caseCount() {
        return jdbc.sql("SELECT count(*) FROM prc_payment_case").query(Long.class).single();
    }
}
