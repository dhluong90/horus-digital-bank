package com.horus.bap.payments;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.in.LimitUseCase;
import com.horus.bap.payments.application.port.in.LimitUseCase.Reserve;
import com.horus.bap.payments.application.service.LimitExpirySweeper;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ScheduledFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Expiry sweep of daily-limit reservations (#160) against a real PostgreSQL. Tan Wei Ming (C-1001) has a daily transfer limit of
 * SGD 600.00 and starts SGD 250.00 payments that stop before they complete. The job is driven directly; the scheduler never fires.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false"})
class LimitExpirySweepTest {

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

    /** The job's first run has an initial delay, but a full module run can still land it inside a test; push it a year out. */
    @TestConfiguration
    static class NoScheduledRuns {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("not used");
            };
        }

        @Bean
        ThreadPoolTaskScheduler taskScheduler() {
            ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler() {
                @Override
                public ScheduledFuture<?> scheduleWithFixedDelay(Runnable task, Instant startTime, Duration delay) {
                    return super.scheduleWithFixedDelay(task, Instant.now().plus(Duration.ofDays(365)), delay);
                }

                @Override
                public ScheduledFuture<?> scheduleWithFixedDelay(Runnable task, Duration delay) {
                    return scheduleWithFixedDelay(task, Instant.now(), delay);
                }
            };
            scheduler.setPoolSize(1);
            return scheduler;
        }
    }

    static final String LIMIT_TYPE = "DAILY_TRANSFER";
    static final Money SGD_250 = Money.ofMinor("SGD", 25_000);
    static final Money SGD_600 = Money.ofMinor("SGD", 60_000);

    @Autowired JdbcClient jdbc;
    @Autowired LimitUseCase limits;
    @Autowired LimitExpirySweeper sweeper;
    @Autowired TransactionTemplate tx;

    @BeforeEach
    void clean() {
        jdbc.sql("TRUNCATE pay_outbox, pay_limit_counter, pay_limit_reservation").update();
    }

    private String reserve(String tenant, String paymentId) {
        return tx.execute(s -> limits.reserve(new Reserve(tenant, "limit:" + paymentId, paymentId, "C-1001", LIMIT_TYPE, null,
                SGD_250, SGD_600, Instant.now().plus(Duration.ofMinutes(30)), "corr-" + paymentId))).reservation().reservationId();
    }

    private void lapse(String reservationId) {
        jdbc.sql("UPDATE pay_limit_reservation SET expires_at = now() - interval '1 minute' WHERE reservation_id = ?")
                .param(reservationId).update();
    }

    private String status(String reservationId) {
        return jdbc.sql("SELECT status FROM pay_limit_reservation WHERE reservation_id = ?").param(reservationId)
                .query(String.class).single();
    }

    private long counter(String tenant) {
        return limits.getCounter(tenant, "C-1001", LIMIT_TYPE, null, "SGD").reserved().minorUnits();
    }

    private int expiredEvents() {
        return jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.limit.expired.v1'")
                .query(Integer.class).single();
    }

    @Test
    void abandonedPaymentGivesItsLimitBackWithoutAnyNewReservation() {
        String stuck = reserve("bank-a", "pmt_stuck");
        assertThat(counter("bank-a")).isEqualTo(25_000);
        lapse(stuck);

        assertThat(sweeper.sweep(10)).isEqualTo(1);

        assertThat(status(stuck)).isEqualTo("EXPIRED");
        assertThat(counter("bank-a")).isZero();
        assertThat(expiredEvents()).isEqualTo(1);
    }

    @Test
    void secondRunFindsNothingAndCountsNothingTwice() {
        lapse(reserve("bank-a", "pmt_once"));
        assertThat(sweeper.sweep(10)).isEqualTo(1);

        assertThat(sweeper.sweep(10)).isZero();

        assertThat(counter("bank-a")).isZero();
        assertThat(expiredEvents()).isEqualTo(1);
    }

    @Test
    void paymentNotYetDueOrAlreadyHandedToTheHubKeepsItsLimit() {
        String notDue = reserve("bank-a", "pmt_fresh");
        String inFlight = reserve("bank-a", "pmt_inflight");
        tx.executeWithoutResult(s -> ((com.horus.bap.payments.application.service.OrderLimits) limits)
                .pinForSubmission("bank-a", inFlight, "pmt_inflight"));
        lapse(inFlight);

        assertThat(sweeper.sweep(10)).isZero();

        assertThat(status(notDue)).isEqualTo("RESERVED");
        assertThat(status(inFlight)).isEqualTo("RESERVED");
        assertThat(counter("bank-a")).isEqualTo(50_000);
    }

    @Test
    void eachTenantsCounterIsReducedOnlyByItsOwnReservations() {
        String a = reserve("bank-a", "pmt_a");
        String b = reserve("bank-b", "pmt_b");
        lapse(a);

        assertThat(sweeper.sweep(10)).isEqualTo(1);

        assertThat(counter("bank-a")).isZero();
        assertThat(counter("bank-b")).isEqualTo(25_000);
        assertThat(status(b)).isEqualTo("RESERVED");
    }

    @Test
    void batchLimitsOneRunAndTheNextRunFinishesTheRest() {
        String first = reserve("bank-a", "pmt_1");
        String second = reserve("bank-a", "pmt_2");
        lapse(first);
        lapse(second);

        assertThat(sweeper.sweep(1)).isEqualTo(1);
        assertThat(counter("bank-a")).isEqualTo(25_000);
        assertThat(sweeper.sweep(1)).isEqualTo(1);
        assertThat(counter("bank-a")).isZero();
    }
}
