package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.adapter.in.kafka.HubEventConsumer;
import com.horus.bap.payments.application.port.in.LimitUseCase;
import com.horus.bap.payments.application.port.in.LimitUseCase.ReleaseByKey;
import com.horus.bap.payments.application.port.in.LimitUseCase.Reserve;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.port.out.CoreHolds;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.PaymentHub.Acknowledged;
import com.horus.bap.payments.application.port.out.PaymentHub.Refused;
import com.horus.bap.payments.application.port.out.PaymentHub.Unconfirmed;
import com.horus.bap.payments.application.service.LimitExceeded;
import com.horus.bap.payments.domain.model.v2.HubStatus;
import com.horus.bap.payments.domain.model.v2.HubUpdate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

/**
 * The daily limit reservation of a Payment Order v2 lives as long as the payment (B1 of #282): it is pinned when the order
 * is handed to the hub, consumed when it settles and released when it fails. The 30-minute reservation TTL must never give
 * back the amount of a payment that is in flight or paid, or two payments sent together could both pass the counter.
 *
 * <p>Tan Wei Ming (party C-1001) has a daily transfer limit of SGD 600.00 and sends SGD 250.00 to his current account.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false"})
@AutoConfigureMockMvc
class OrderV2LimitTest {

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

    static final Instant T0 = Instant.parse("2026-12-09T02:00:00Z");
    static final MovableClock CLOCK = new MovableClock(T0);

    @TestConfiguration
    static class Config {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("tests use the jwt() post processor");
            };
        }

        @Bean
        @Primary
        Clock movableClock() {
            return CLOCK;
        }
    }

    static final String SPEC = "api/openapi.yaml";
    static final String P1 = "pmt_01JD00000000000000000000L1";
    static final String E2E = "E2E01JD00000000000000000000L1";
    static final String LIMIT_TYPE = "DAILY_TRANSFER";
    static final Duration TTL = Duration.ofSeconds(1_800);
    static final Money SGD_250 = Money.ofMinor("SGD", 25_000);
    static final Money SGD_600 = Money.ofMinor("SGD", 60_000);

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired OrderV2UseCase orders;
    @Autowired LimitUseCase limits;
    @Autowired TransactionTemplate tx;
    @Autowired ObjectMapper json;
    @MockitoBean PaymentHub hub;
    @MockitoBean CoreHolds holds;
    @MockitoBean com.horus.bap.payments.application.port.out.CoreAccounts core;

    @BeforeEach
    void clean() {
        CLOCK.set(T0);
        // both accounts are his own: the core names him as their owner
        for (String account : java.util.List.of("100-200001-1", "0123456789")) {
            org.mockito.Mockito.when(core.facts("bank-a", account)).thenReturn(java.util.Optional.of(
                    new com.horus.bap.payments.domain.model.AccountFacts(account, "C-1001", "EVERYDAY", "SGD", "ACTIVE", java.util.List.of())));
        }
        jdbc.sql("TRUNCATE pay_order, pay_idempotency, pay_outbox, pay_hub_inbox, pay_limit_counter, pay_limit_reservation")
                .update();
    }

    static RequestPostProcessor service(String tenant) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant)).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.write"),
                new SimpleGrantedAuthority("SCOPE_svc:payments.read"));
    }

    private ResultActions call(String op, String key, String body) throws Exception {
        var req = post("/api/v2/payment-orders/" + P1 + op).with(service("bank-a")).header("Idempotency-Key", key);
        if (body != null) {
            req = req.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(req).andExpect(openApi().isValid(SPEC));
    }

    private LimitUseCase.ReservationView reserve(String paymentId, Money amount, Money limit) {
        return tx.execute(s -> limits.reserve(new Reserve("bank-a", "limit:" + paymentId, paymentId, "C-1001", LIMIT_TYPE, null,
                amount, limit, CLOCK.instant().plus(TTL), "corr-" + paymentId)));
    }

    /** Creates, validates and authorises P1 against a real limit reservation of SGD 250.00 out of SGD 600.00. */
    private String authorised() throws Exception {
        String reservationId = reserve(P1, SGD_250, SGD_600).reservation().reservationId();
        mvc.perform(post("/api/v2/payment-orders").with(service("bank-a")).header("Idempotency-Key", "c1")
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"paymentId":"%s","paymentType":"OWN_TRANSFER","partyId":"C-1001",
                                 "debtorAccount":{"accountId":"100-200001-1","name":"Tan Wei Ming"},
                                 "amount":{"currency":"SGD","amountMinor":25000},
                                 "creditor":{"kind":"ACCOUNT","accountNumber":"0123456789"},
                                 "uetr":"7c9e6679-7425-40de-944b-e07fc1f90ae7","endToEndId":"%s"}""".formatted(P1, E2E)))
                .andExpect(status().isCreated());
        call(":validate", "v1", "{}").andExpect(status().isOk());
        call(":authorise", "a1", "{\"limitReservationId\":\"" + reservationId + "\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AUTHORISED"));
        return reservationId;
    }

    private static HubUpdate update(HubStatus s, long sequence) {
        return new HubUpdate(s, "HUB-77", null, null, T0.plusSeconds(sequence), sequence, null);
    }

    private String hubEvent(String id, String status, long sequence) {
        return """
                {"specversion":"1.0","id":"%s","type":"payment-hub.payment.%s","tenantid":"bank-a","correlationid":"corr-1",
                 "data":{"paymentId":"%s","endToEndId":"%s","hubStatus":"%s","hubReference":"HUB-77","hubSequence":%d,
                 "statusAt":"2026-12-09T02:00:05Z"}}""".formatted(id, status.toLowerCase(), P1, E2E, status, sequence);
    }

    private String reservationStatus(String reservationId) {
        return jdbc.sql("SELECT status FROM pay_limit_reservation WHERE tenant_id = 'bank-a' AND reservation_id = ?")
                .param(reservationId).query(String.class).single();
    }

    private long counter() {
        return limits.getCounter("bank-a", "C-1001", LIMIT_TYPE, null, "SGD").reserved().minorUnits();
    }

    private int events(String type) {
        return jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type = ?").param(type).query(Integer.class).single();
    }

    @Test
    void settledPaymentStaysInTheCounterPastTheTtlSoTwoPaymentsSentTogetherCannotBothPass() throws Exception {
        // Given P1 settled at the hub
        String reservationId = authorised();
        when(hub.submit(eq("bank-a"), any())).thenReturn(new Acknowledged(update(HubStatus.ACCP, 1)));
        call(":submit-to-hub", "s1", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ROUTED"));
        assertThat(new HubEventConsumer(orders, json).handle(hubEvent("evt-3", "ACSC", 3))).isTrue();
        assertThat(reservationStatus(reservationId)).isEqualTo("CONSUMED");

        // When the reservation's 30-minute TTL has passed and two more SGD 250.00 payments reserve at the same moment
        CLOCK.set(T0.plus(TTL).plusSeconds(60));
        List<Object> outcomes = reserveTogether("pmt_01JD00000000000000000000L2", "pmt_01JD00000000000000000000L3");

        // Then the settled SGD 250.00 is still counted: 250 + 250 fits in 600, a third 250 does not
        assertThat(outcomes).filteredOn(o -> o instanceof LimitUseCase.ReservationView).hasSize(1);
        assertThat(outcomes).filteredOn(o -> o instanceof LimitExceeded).hasSize(1);
        assertThat(counter()).isEqualTo(50_000);
        assertThat(reservationStatus(reservationId)).isEqualTo("CONSUMED");
        assertThat(events("payments.limit.expired.v1")).isZero();
    }

    @Test
    void unknownPaymentStaysInTheCounterPastTheTtl() throws Exception {
        // Given P1 handed to the hub with no answer, then marked UNKNOWN by the wait
        String reservationId = authorised();
        when(hub.submit(eq("bank-a"), any())).thenReturn(new Unconfirmed("read timed out"));
        call(":submit-to-hub", "s1", null).andExpect(status().isOk());
        call(":mark-status-unknown", "u1", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UNKNOWN"));

        // When the TTL has passed and the party tries SGD 400.00 more against the SGD 600.00 limit
        CLOCK.set(T0.plus(TTL).plusSeconds(60));

        // Then the in-flight SGD 250.00 still counts, so 250 + 400 > 600 is refused, and nothing expired
        assertThatThrownBy(() -> reserve("pmt_01JD00000000000000000000L4", Money.ofMinor("SGD", 40_000), SGD_600))
                .isInstanceOf(LimitExceeded.class);
        assertThat(counter()).isEqualTo(25_000);
        assertThat(reservationStatus(reservationId)).isEqualTo("RESERVED");
        assertThat(events("payments.limit.expired.v1")).isZero();
    }

    @Test
    void aPaymentThatWaitsForItsCustomerStaysInTheCounterPastTheTtlUntilItEnds() throws Exception {
        // Given P1 waiting for Tan Wei Ming to confirm it, with its reservation on the order (#716, D-155)
        String reservationId = reserve(P1, SGD_250, SGD_600).reservation().reservationId();
        mvc.perform(post("/api/v2/payment-orders").with(service("bank-a")).header("Idempotency-Key", "c1")
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"paymentId":"%s","paymentType":"OWN_TRANSFER","partyId":"C-1001",
                                 "debtorAccount":{"accountId":"100-200001-1","name":"Tan Wei Ming"},
                                 "amount":{"currency":"SGD","amountMinor":25000},
                                 "creditor":{"kind":"ACCOUNT","accountNumber":"0123456789"},
                                 "uetr":"7c9e6679-7425-40de-944b-e07fc1f90ae7","endToEndId":"%s"}""".formatted(P1, E2E)))
                .andExpect(status().isCreated());
        call(":validate", "v1", "{}").andExpect(status().isOk());
        call(":request-authorisation", "r1", "{\"limitReservationId\":\"" + reservationId + "\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_AUTH"));

        // When almost two hours have passed, then the SGD 250.00 still counts: 250 + 400 > 600 is refused
        CLOCK.set(T0.plus(Duration.ofMinutes(119)));
        assertThatThrownBy(() -> reserve("pmt_01JD00000000000000000000L4", Money.ofMinor("SGD", 40_000), SGD_600))
                .isInstanceOf(LimitExceeded.class);
        assertThat(reservationStatus(reservationId)).isEqualTo("RESERVED");
        assertThat(events("payments.limit.expired.v1")).isZero();

        // And the end of the order gives it back once
        call(":expire", "e1", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("EXPIRED"));
        assertThat(reservationStatus(reservationId)).isEqualTo("RELEASED");
        assertThat(counter()).isZero();
        assertThat(events("payments.limit.released.v1")).isEqualTo(1);
    }

    // ---- the check before a payment that waited is sent (#716) ---------------------------------------------------------

    private static final Money SGD_1_000 = Money.ofMinor("SGD", 100_000);
    private static final Money SGD_8_000 = Money.ofMinor("SGD", 800_000);
    private static final Money SGD_20_000 = Money.ofMinor("SGD", 2_000_000);

    private String reserveOn(String channel, String paymentId, Money amount) {
        return tx.execute(s -> limits.reserve(new Reserve("bank-a", "limit:" + paymentId, paymentId, "C-1001", LIMIT_TYPE, null, amount, SGD_20_000,
                CLOCK.instant().plus(TTL), "corr-" + paymentId, channel))).reservation().reservationId();
    }

    private void cap(String channel, long daily, long perPayment) {
        jdbc.sql("""
                INSERT INTO pay_bank_limit_cap (tenant_id, limit_type, channel, currency, daily_minor, per_payment_minor, change_id, approved_by, approved_at)
                VALUES ('bank-a', ?, ?, 'SGD', ?, ?, 'bcc_1', 'op-checker', now())
                ON CONFLICT (tenant_id, limit_type, channel) DO UPDATE SET daily_minor = excluded.daily_minor, per_payment_minor = excluded.per_payment_minor
                """).params(LIMIT_TYPE, channel, daily, perPayment).update();
    }

    private void createP1() throws Exception {
        mvc.perform(post("/api/v2/payment-orders").with(service("bank-a")).header("Idempotency-Key", "c1")
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"paymentId":"%s","paymentType":"OWN_TRANSFER","partyId":"C-1001",
                                 "debtorAccount":{"accountId":"100-200001-1","name":"Tan Wei Ming"},
                                 "amount":{"currency":"SGD","amountMinor":100000},
                                 "creditor":{"kind":"ACCOUNT","accountNumber":"0123456789"},
                                 "uetr":"7c9e6679-7425-40de-944b-e07fc1f90ae7","endToEndId":"%s"}""".formatted(P1, E2E)))
                .andExpect(status().isCreated());
    }

    private ResultActions sendCheck(String reservationId, String channel) throws Exception {
        return mvc.perform(get("/api/v2/payment-orders/" + P1 + "/send-check").with(service("bank-a")).param("limitReservationId", reservationId)
                .param("channel", channel)).andExpect(openApi().isValid(SPEC));
    }

    /** S$1,000.00 on the phone waits, S$8,000.00 goes on the web in between: nothing was lowered, so the phone payment may still be sent. */
    @Test
    void aWaitingPaymentStillFitsWhenAnotherChannelPaidInBetweenAndNothingWasLowered() throws Exception {
        cap("MOBILE", 500_000, 500_000);
        cap("WEB", 1_000_000, 1_000_000);
        try {
            createP1();
            String waiting = reserveOn("MOBILE", P1, SGD_1_000);
            CLOCK.set(T0.plusSeconds(60));
            reserveOn("WEB", "pmt_01JD00000000000000000000L5", SGD_8_000);
            assertThat(counter()).isEqualTo(900_000);

            sendCheck(waiting, "MOBILE").andExpect(status().isOk()).andExpect(jsonPath("$.fitsLimits").value(true))
                    .andExpect(jsonPath("$.reasonCode").doesNotExist()).andExpect(jsonPath("$.countedToday.amountMinor").value(100_000));

            // A figure lowered during the wait stops it: the day first, then one payment.
            cap("MOBILE", 99_999, 500_000);
            sendCheck(waiting, "MOBILE").andExpect(jsonPath("$.fitsLimits").value(false)).andExpect(jsonPath("$.reasonCode").value("LIMIT_EXCEEDED"));
            cap("MOBILE", 500_000, 99_999);
            sendCheck(waiting, "MOBILE").andExpect(jsonPath("$.reasonCode").value("PER_PAYMENT_LIMIT_EXCEEDED"));
            cap("MOBILE", 500_000, 500_000);
            jdbc.sql("INSERT INTO pay_customer_limit (tenant_id, party_id, limit_type, currency, daily_minor, updated_at) "
                    + "VALUES ('bank-a', 'C-1001', ?, 'SGD', 99999, now())").param(LIMIT_TYPE).update();
            sendCheck(waiting, "MOBILE").andExpect(jsonPath("$.reasonCode").value("LIMIT_EXCEEDED"));
        } finally {
            jdbc.sql("DELETE FROM pay_bank_limit_cap").update();
            jdbc.sql("DELETE FROM pay_customer_limit").update();
        }
    }

    @Test
    void whatWasReservedBeforeThePaymentCountsWithItAndWhatWasGivenBackDoesNot() throws Exception {
        createP1();
        reserveOn("WEB", "pmt_01JD00000000000000000000L6", SGD_8_000);
        CLOCK.set(T0.plusSeconds(60));
        String waiting = reserveOn("MOBILE", P1, SGD_1_000);
        sendCheck(waiting, "MOBILE").andExpect(jsonPath("$.countedToday.amountMinor").value(900_000));
        tx.executeWithoutResult(s -> limits.releaseByKey(new ReleaseByKey("bank-a", "limit:pmt_01JD00000000000000000000L6", "corr-1")));
        sendCheck(waiting, "MOBILE").andExpect(jsonPath("$.countedToday.amountMinor").value(100_000));
    }

    @Test
    void aReservationOfAnotherPaymentAnotherPartyOrNoneIsNeverAccepted() throws Exception {
        createP1();
        String another = reserveOn("MOBILE", "pmt_01JD00000000000000000000L7", SGD_1_000);
        String ofMei = tx.execute(s -> limits.reserve(new Reserve("bank-a", "limit:mei", P1, "C-1002", LIMIT_TYPE, null, SGD_1_000, SGD_20_000,
                CLOCK.instant().plus(TTL), "corr-mei", "MOBILE"))).reservation().reservationId();
        call(":validate", "v1", "{}").andExpect(status().isOk());
        for (String id : List.of(another, ofMei, "lim_01JD0000000000000000000ZZZ")) {
            sendCheck(id, "MOBILE").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PAYMENT_STATE_CONFLICT"));
            call(":request-authorisation", "r-" + id, "{\"limitReservationId\":\"" + id + "\"}").andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("PAYMENT_STATE_CONFLICT"));
        }
        assertThat(jdbc.sql("SELECT count(*) FROM pay_limit_reservation WHERE pinned_at IS NOT NULL").query(Integer.class).single()).isZero();
        assertThat(orders.get("bank-a", P1).order().status().name()).isEqualTo("VALIDATED");

        // The end of the order leaves what was reserved for the other payment alone.
        call(":authorise", "a1", "{\"limitReservationId\":\"" + another + "\"}").andExpect(status().isOk());
        call(":submit-to-hub", "s1", null).andExpect(status().isConflict());
        // An authorised order cannot be rejected; a refusal of the hub ends it and gives back what the order names.
        assertThat(new HubEventConsumer(orders, json).handle(hubEvent("evt-9", "RJCT", 9))).isTrue();
        assertThat(orders.get("bank-a", P1).order().status().name()).isEqualTo("FAILED");
        assertThat(reservationStatus(another)).isEqualTo("RESERVED");
    }

    @Test
    void aReservationThatEndedAnswers409() throws Exception {
        createP1();
        String waiting = reserveOn("MOBILE", P1, SGD_1_000);
        tx.executeWithoutResult(s -> limits.releaseByKey(new ReleaseByKey("bank-a", "limit:" + P1, "corr-1")));
        sendCheck(waiting, "MOBILE").andExpect(status().isConflict());
    }

    @Test
    void failedPaymentReleasesTheReservationOnceAndTheProcessReleaseIsANoop() throws Exception {
        // Given P1 refused by the hub
        String reservationId = authorised();
        when(hub.submit(eq("bank-a"), any())).thenReturn(new Refused("HUB_REJECTED", "Account closed", "AC04", "HUB-78"));
        call(":submit-to-hub", "s1", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"));

        // Then the reservation was released with the order's state change
        assertThat(reservationStatus(reservationId)).isEqualTo("RELEASED");
        assertThat(counter()).isZero();

        // And the process's release by key afterwards changes nothing
        var again = tx.execute(s -> limits.releaseByKey(new ReleaseByKey("bank-a", "limit:" + P1, "corr-1")));
        assertThat(again.status()).isEqualTo("RELEASED");
        assertThat(counter()).isZero();
        assertThat(events("payments.limit.released.v1")).isEqualTo(1);
    }

    /**
     * Runs each reservation on its own platform thread and releases them together at a barrier. The shared common pool is
     * not used: on a small CI runner it may not give the second task a thread while the first one blocks at the barrier.
     */
    private List<Object> reserveTogether(String... paymentIds) throws Exception {
        CyclicBarrier start = new CyclicBarrier(paymentIds.length);
        ExecutorService threads = Executors.newFixedThreadPool(paymentIds.length);
        try {
            List<Future<Object>> runs = new ArrayList<>();
            for (String id : paymentIds) {
                runs.add(threads.submit(() -> {
                    start.await(30, TimeUnit.SECONDS);
                    try {
                        return reserve(id, SGD_250, SGD_600);
                    } catch (LimitExceeded e) {
                        return e;
                    }
                }));
            }
            List<Object> outcomes = new ArrayList<>();
            for (Future<Object> run : runs) {
                outcomes.add(run.get(60, TimeUnit.SECONDS));
            }
            return outcomes;
        } finally {
            threads.shutdownNow();
        }
    }

    /** A clock the test moves forward; shared with the application through a primary bean. */
    static final class MovableClock extends Clock {
        private volatile Instant now;

        MovableClock(Instant now) {
            this.now = now;
        }

        void set(Instant instant) {
            now = instant;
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
            return now;
        }
    }
}
