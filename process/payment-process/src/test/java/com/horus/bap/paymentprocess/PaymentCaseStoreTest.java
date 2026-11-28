package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.domain.model.CaseStatus;
import com.horus.bap.paymentprocess.domain.model.LimitDecision;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(properties = {
        "payment-process.downstream.payments-url=http://unused",
        "payment-process.downstream.ledger-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=5000ms"})
@ActiveProfiles("dev")
class PaymentCaseStoreTest {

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
    static class StubJwt {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("not used");
            };
        }
    }

    @Autowired CaseStore cases;

    @Test
    void persistsAndUpdatesStageAttemptsReservationsAndResultMapsInPostgres() {
        Instant now = Instant.parse("2026-11-28T11:00:00Z");
        PaymentCase initial = PaymentCase.open("bank-a", "pmt_store_1", "cust-1", "OWN_TRANSFER", "acc-1", "acc-2",
                Money.ofMinor("SGD", 15_000L), "rent", "e2e-store-1", "uetr-store-1", now);
        cases.insert(initial);

        PaymentCase loaded = cases.find("bank-a", "pmt_store_1").orElseThrow();
        assertThat(loaded.stage()).isEqualTo("INITIATED");
        assertThat(loaded.profileVersion()).isEqualTo(1);
        assertThat(loaded.attempts()).isEmpty();
        assertThat(loaded.reservations()).isEmpty();
        assertThat(loaded.limit()).isEmpty();
        assertThat(loaded.reserve()).isEmpty();
        assertThat(loaded.screen()).isEmpty();

        PaymentCase updated = loaded
                .withLimitDecision(new LimitDecision("pay-limits", 1, "ALLOW", "R-1", null))
                .bumpAttempt("pay-screening-v1")
                .withScreen(Map.of("outcome", "CLEAR", "caseId", "scr-99"))
                .withReservation("limitReservationId", "lr-99")
                .withReserve(Map.of("outcome", "RESERVED", "holdId", "hold-99"))
                .completed("hold-99", "jrnl-99", now.plusSeconds(10));
        cases.update(updated);

        PaymentCase reread = cases.find("bank-a", "pmt_store_1").orElseThrow();
        assertThat(reread.status()).isEqualTo(CaseStatus.COMPLETED);
        assertThat(reread.stage()).isEqualTo("COMPLETED");
        assertThat(reread.attempts()).containsEntry("pay-limits", 1).containsEntry("pay-screening-v1", 1);
        assertThat(reread.reservations()).containsEntry("limitReservationId", "lr-99").containsEntry("holdId", "hold-99");
        assertThat(reread.limit()).containsEntry("outcome", "ALLOW").containsEntry("ruleSet", "pay-limits");
        assertThat(reread.screen()).containsEntry("outcome", "CLEAR").containsEntry("caseId", "scr-99");
        assertThat(reread.reserve()).containsEntry("status", "CAPTURED").containsEntry("holdId", "hold-99")
                .containsEntry("journalId", "jrnl-99");
    }
}
