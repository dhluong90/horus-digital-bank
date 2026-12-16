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
    @Autowired org.springframework.jdbc.core.simple.JdbcClient jdbc;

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

    private static PaymentCase thirdParty(String tenant, String id, String customer, String type, long minor, Instant at) {
        return PaymentCase.open(tenant, id, customer, type, "acc-1", "0123456789", "DBSSSGSG", "Lim Mei Ling",
                Money.ofMinor("SGD", minor), null, "e2e-" + id, "uetr-" + id, at);
    }

    /** #302: the total since the device was bound counts pending and completed cases of this customer and tenant, not rejected or own-account ones. */
    @Test
    void CO_302_liveTotalSinceCountsOnlyTheCustomersLiveThirdPartyPaymentsInTheWindow() {
        Instant bound = Instant.parse("2026-12-12T06:00:00Z");
        cases.insert(thirdParty("bank-a", "co_before", "cust-co", "SG_FAST_ACCOUNT", 90_000, bound.minusSeconds(60)));
        cases.insert(thirdParty("bank-a", "co_live", "cust-co", "SG_FAST_ACCOUNT", 15_000, bound.plusSeconds(60)));
        cases.insert(thirdParty("bank-a", "co_done", "cust-co", "SG_FAST_ACCOUNT", 2_500, bound.plusSeconds(120)));
        cases.update(cases.find("bank-a", "co_done").orElseThrow().completed("h", "j", bound.plusSeconds(130)));
        cases.insert(thirdParty("bank-a", "co_rejected", "cust-co", "SG_FAST_ACCOUNT", 40_000, bound.plusSeconds(180)));
        cases.update(cases.find("bank-a", "co_rejected").orElseThrow().rejected("LIMIT_EXCEEDED", "x", bound.plusSeconds(190)));
        cases.insert(thirdParty("bank-a", "co_own", "cust-co", "INTERNAL_TRANSFER", 70_000, bound.plusSeconds(240)));
        cases.insert(thirdParty("bank-a", "co_other_customer", "cust-other", "SG_FAST_ACCOUNT", 11_000, bound.plusSeconds(60)));
        cases.insert(thirdParty("bank-b", "co_other_tenant", "cust-co", "SG_FAST_ACCOUNT", 12_000, bound.plusSeconds(60)));
        cases.insert(thirdParty("bank-a", "co_this", "cust-co", "SG_FAST_ACCOUNT", 99_999, bound.plusSeconds(300)));

        Money total = cases.liveTotalSince("bank-a", "cust-co", "SGD", bound, java.util.Set.of("INTERNAL_TRANSFER"), "co_this");

        assertThat(total).isEqualTo(Money.ofMinor("SGD", 17_500));
    }

    @Test
    void CO_302_theCaseKeepsTheDeviceAndWhenPaymentsOpenAgain() {
        Instant now = Instant.parse("2026-12-12T08:42:00Z");
        PaymentCase c = thirdParty("bank-a", "co_opens", "cust-co", "SG_FAST_ACCOUNT", 50_000, now).withDevice("dev_new");
        cases.insert(c);
        Instant opens = now.plusSeconds(36_000);
        cases.update(cases.find("bank-a", "co_opens").orElseThrow().withOpensAt(opens).rejected("COOLING_OFF_ACTIVE", "x", now));

        PaymentCase back = cases.find("bank-a", "co_opens").orElseThrow();
        assertThat(back.deviceId()).isEqualTo("dev_new");
        assertThat(back.opensAt()).isEqualTo(opens);
        assertThat(back.reasonCode()).isEqualTo("COOLING_OFF_ACTIVE");
    }

    /** An's review of #510: a card number kept in the case is sealed while the case is open and gone when it ends. */
    @Test
    void aBillReferenceIsSealedInTheTableAndDeletedWhenTheCaseEnds() {
        String card = "5555555555554444";
        Instant now = Instant.parse("2026-12-16T03:00:00Z");
        cases.insert(PaymentCase.openBiller("bank-a", "pmt_store_bill", "C-1001", "BILL_PAYMENT", "acc-1", "OWN-CARD", card,
                Money.ofMinor("SGD", 2_500L), null, "e2e-store-bill", "uetr-store-bill", now));

        assertThat(jdbc.sql("SELECT attrs FROM prc_payment_case WHERE payment_id = 'pmt_store_bill'").query(String.class).single())
                .doesNotContain(card).contains("enc.v1.").contains("OWN-CARD");
        assertThat(cases.find("bank-a", "pmt_store_bill").orElseThrow().billReference()).isEqualTo(card);

        PaymentCase open = cases.find("bank-a", "pmt_store_bill").orElseThrow();
        cases.update(open.rejected("CUSTOMER_REQUEST", "stopped", now.plusSeconds(5)));

        assertThat(jdbc.sql("SELECT attrs FROM prc_payment_case WHERE payment_id = 'pmt_store_bill'").query(String.class).single())
                .doesNotContain(card, "enc.v1.").contains("OWN-CARD");
        assertThat(cases.find("bank-a", "pmt_store_bill").orElseThrow().billReference()).isNull();
    }
}
