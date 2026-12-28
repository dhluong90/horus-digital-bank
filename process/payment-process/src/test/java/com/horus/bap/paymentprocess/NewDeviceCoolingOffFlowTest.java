package com.horus.bap.paymentprocess;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.port.out.DeviceGateway;
import com.horus.bap.paymentprocess.application.service.OrderEventCorrelator;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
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
import org.springframework.security.oauth2.jwt.JwtDecoder;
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
 * #302: Satish Kumar (C-1001) bound a new phone two hours ago. With the cooling-off on (12 hours, SGD 200.00 in total), a SGD 500.00
 * payment to a saved payee is refused before any limit is reserved and the case says when payments open again. SGD 150.00 goes
 * through, a second SGD 100.00 pushes the total over, and a payment from his old phone (bound for days) is not held.
 */
@SpringBootTest(properties = {"payment-process.downstream.payments-url=http://unused", "payment-process.downstream.ledger-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=100ms", "payment-process.hub-wait.status-timeout=PT1S",
        "payment-process.hub-wait.max-queries=1", "payment-process.hub-wait.tick=PT1S", "payment-process.hub-wait.pending-tick=PT1S",
        "payment-process.new-device.enabled=true"})
@ActiveProfiles("dev")
@AutoConfigureMockMvc
class NewDeviceCoolingOffFlowTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    static final String SPEC = "api/openapi.yaml";
    static final String NEW_PHONE = "dev_new";
    static final String OLD_PHONE = "dev_old";
    static final String PAYEE = "pye_01JD0000000000000000000001";

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=payment_process");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
    }

    /** iam stood in: the new phone was bound two hours ago, the old one five days ago. */
    static final class FakeIam implements DeviceGateway {
        // PostgreSQL keeps microseconds; Linux clocks give nanoseconds, so the value is cut to microseconds up front.
        volatile boolean oldPhoneKnown = true;
        volatile Instant newPhoneBoundAt = Instant.now().minus(Duration.ofHours(2)).truncatedTo(ChronoUnit.MICROS);
        /** What happens elsewhere while iam has not answered yet; it runs once. */
        final java.util.concurrent.atomic.AtomicReference<Runnable> meanwhile = new java.util.concurrent.atomic.AtomicReference<>();

        @Override
        public Optional<DeviceFacts> deviceFacts(String tenantId, String partyId, String deviceId) {
            Runnable first = meanwhile.getAndSet(null);
            if (first != null) {
                first.run();
            }
            return switch (deviceId) {
                case NEW_PHONE -> Optional.of(new DeviceFacts(deviceId, "ACTIVE", newPhoneBoundAt));
                case OLD_PHONE -> !oldPhoneKnown ? Optional.empty() : Optional.of(new DeviceFacts(deviceId, "ACTIVE", Instant.now().minus(Duration.ofDays(5))));
                default -> Optional.empty();
            };
        }
    }

    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        FakeDownstreams fakeDownstreams() {
            return new FakeDownstreams();
        }

        @Bean
        @Primary
        FakeIam fakeIam() {
            return new FakeIam();
        }

        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("tests use the jwt() post processor");
            };
        }
    }

    @Autowired MockMvc mvc;
    @Autowired FakeDownstreams downstream;
    @Autowired FakeIam iam;
    @Autowired OrderEventCorrelator events;
    @Autowired ObjectMapper json;
    @Autowired CaseStore cases;
    @Autowired ProcessEngine engine;
    @Autowired org.springframework.jdbc.core.simple.JdbcClient jdbc;

    private PaymentProcessDrain processes;

    @BeforeEach
    void reset() {
        downstream.reset();
        iam.oldPhoneKnown = true;
        iam.meanwhile.set(null);
        iam.newPhoneBoundAt = Instant.now().minus(Duration.ofHours(2)).truncatedTo(ChronoUnit.MICROS);
        processes = new PaymentProcessDrain(cases, engine, json);
        // Each test starts with no earlier payment of Satish's, so the total it reads is its own.
        jdbc.sql("delete from prc_payment_case").update();
    }

    @AfterEach
    void drain() {
        processes.drain();
    }

    private static RequestPostProcessor satishOn(String device) {
        return ExchangedTokens.jwt("bank-a", "C-1001", j -> {
            if (device != null) {
                j.claim("device_id", device);
            }
        }).authorities(new SimpleGrantedAuthority("SCOPE_svc:payment.start"), new SimpleGrantedAuthority("SCOPE_svc:payment.read"),
                new SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL"));
    }

    private static String toSavedPayee(long minor) {
        return "{\"paymentType\":\"SG_FAST_ACCOUNT\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\",\"payeeId\":\"" + PAYEE
                + "\",\"creditorAccount\":{\"accountNumber\":\"0123456789\",\"bankCode\":\"DBSSSGSG\",\"name\":\"Lim Mei Ling\"},"
                + "\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":" + minor + "}}";
    }

    /** The same payment for 4 January 2027. */
    private String schedule(String key, String device, long minor) throws Exception {
        String body = toSavedPayee(minor).replaceFirst("\\{", "{\"requestedExecutionDate\":\"2027-01-04\",");
        MvcResult accepted = processes.track(mvc.perform(post("/process/v1/payments").with(satishOn(device)).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn());
        assertThat(accepted.getResponse().getStatus()).isEqualTo(202);
        return json.readTree(accepted.getResponse().getContentAsString()).get("paymentId").asString();
    }

    private JsonNode read(String id) throws Exception {
        return json.readTree(mvc.perform(get("/process/v1/payments/" + id).with(satishOn(OLD_PHONE))).andReturn().getResponse()
                .getContentAsString());
    }

    private JsonNode pay(String key, String device, long minor) throws Exception {
        MvcResult accepted = processes.track(mvc.perform(post("/process/v1/payments").with(satishOn(device)).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(toSavedPayee(minor))).andReturn());
        assertThat(accepted.getResponse().getStatus()).isEqualTo(202);
        String id = json.readTree(accepted.getResponse().getContentAsString()).get("paymentId").asString();
        processes.awaitEnded(id);
        return json.readTree(mvc.perform(get("/process/v1/payments/" + id).with(satishOn(device))).andExpect(openApi().isValid(SPEC))
                .andReturn().getResponse().getContentAsString());
    }

    @Test
    void CO_302_fiveHundredDollarsOnAPhoneBoundTwoHoursAgoIsRefusedWithTheOpeningTime() throws Exception {
        Instant bound = iam.newPhoneBoundAt;
        JsonNode done = pay("k-500", NEW_PHONE, 50_000);

        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("COOLING_OFF_ACTIVE");
        // Twelve hours after the binding, from iam's own time, not from the clock of this request.
        assertThat(Instant.parse(done.get("opensAt").asString())).isEqualTo(bound.plus(Duration.ofHours(12)));
        // Refused before any limit was reserved and nothing went to the hub.
        assertThat(downstream.calls).contains("validateOrder", "rejectOrder").doesNotContain("reserveLimit", "submitToHub");
        // No threshold or total reaches the customer.
        assertThat(done.get("reasonMessage").asString()).doesNotContain("200", "SGD");
        assertThat(done.has("limit")).isFalse();
    }

    @Test
    void CO_302_aSmallPaymentToASavedPayeeOnTheNewPhoneIsRefusedOnlyOnceTheTotalIsOver() throws Exception {
        assertThat(pay("k-150", NEW_PHONE, 15_000).get("status").asString()).isEqualTo("COMPLETED");
        JsonNode second = pay("k-100", NEW_PHONE, 10_000);
        assertThat(second.get("status").asString()).isEqualTo("REJECTED");
        assertThat(second.get("reasonCode").asString()).isEqualTo("COOLING_OFF_ACTIVE");
        assertThat(second.has("opensAt")).isTrue();
    }

    /** D-104: during the window a new payee cannot be paid at all, even a small amount. */
    @Test
    void CO_302_aNewPayeeIsRefusedEvenForTenDollars() throws Exception {
        downstream.newPayees.add(PAYEE);
        JsonNode done = pay("k-new-payee", NEW_PHONE, 1_000);
        assertThat(done.get("reasonCode").asString()).isEqualTo("COOLING_OFF_ACTIVE");
    }

    @Test
    void CO_302_afterTheWindowThePaymentGoesThrough() throws Exception {
        iam.newPhoneBoundAt = Instant.now().minus(Duration.ofHours(13));
        JsonNode done = pay("k-after", NEW_PHONE, 50_000);
        assertThat(done.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(done.has("opensAt")).isFalse();
    }

    @Test
    void CO_302_theOldPhoneIsNotHeld() throws Exception {
        assertThat(pay("k-old", OLD_PHONE, 50_000).get("status").asString()).isEqualTo("COMPLETED");
    }

    /** D-122: the device is judged when the payment is made. On its day the phone may be gone, and the payment is still sent. */
    @Test
    void aPaymentMadeAheadOnTheOldPhoneIsSentOnItsDayWithoutAskingForTheDeviceAgain() throws Exception {
        String id = schedule("k-ahead-old", OLD_PHONE, 50_000);
        org.awaitility.Awaitility.await("waits for its day").atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(100))
                .until(() -> read(id).has("scheduledFor"));
        processes.awaitListening(jdbc, id);
        iam.oldPhoneKnown = false;
        downstream.activate(id);
        assertThat(events.handleMessage("{\"specversion\":\"1.0\",\"id\":\"evt-day-" + id + "\",\"type\":\"payments.order.activated.v2\","
                + "\"tenantid\":\"bank-a\",\"data\":{\"paymentId\":\"" + id + "\"}}")).isEqualTo(OrderEventCorrelator.Result.CORRELATED);

        processes.awaitEnded(id);
        assertThat(read(id).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.calls).containsSubsequence("validateOrder", "reserveLimit", "submitToHub");
    }

    /** A payment for a later date is refused when it is made, on the new phone or on none. */
    @Test
    void aPaymentMadeAheadOnTheNewPhoneOrOnNoneIsRefusedAtOnce() throws Exception {
        for (String device : new String[] {NEW_PHONE, null}) {
            String id = schedule("k-ahead-" + device, device, 50_000);
            processes.awaitEnded(id);
            JsonNode done = read(id);
            assertThat(done.get("status").asString()).isEqualTo("REJECTED");
            assertThat(done.get("reasonCode").asString()).isEqualTo("COOLING_OFF_ACTIVE");
            assertThat(done.has("opensAt")).isTrue();
        }
        assertThat(downstream.calls).contains("rejectOrder").doesNotContain("requestAuthorisation", "validateOrder", "submitToHub");
    }

    private String onlyOrder() {
        return downstream.orders.keySet().iterator().next();
    }

    /**
     * iam answers so late that the day comes first. The event finds no waiting case and is dropped after its retries, so none is sent here:
     * the case reads the order itself and pays it.
     */
    @Test
    void aDayThatComesWhileTheDeviceIsStillReadIsNotMissed() throws Exception {
        iam.meanwhile.set(() -> downstream.activate(onlyOrder()));
        String id = schedule("k-ahead-late-day", OLD_PHONE, 50_000);
        processes.awaitEnded(id);
        assertThat(read(id).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.calls).containsSubsequence("validateOrder", "reserveLimit", "submitToHub");
    }

    @Test
    void aCancelWhileTheDeviceIsStillReadEndsTheCase() throws Exception {
        iam.meanwhile.set(() -> downstream.cancel(onlyOrder()));
        String id = schedule("k-ahead-late-cancel", OLD_PHONE, 50_000);
        processes.awaitEnded(id);
        JsonNode done = read(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("SCHEDULE_CANCELLED");
        assertThat(downstream.calls).doesNotContain("validateOrder", "reserveLimit", "submitToHub");
    }

    /** The new phone would refuse it, but the customer cancelled it first: it ends as cancelled, and nobody has to repair it. */
    @Test
    void aPaymentCancelledBeforeTheNewPhoneIsRefusedEndsAsCancelled() throws Exception {
        iam.meanwhile.set(() -> downstream.cancel(onlyOrder()));
        String id = schedule("k-ahead-cancel-refused", NEW_PHONE, 50_000);
        processes.awaitEnded(id);
        JsonNode done = read(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("SCHEDULE_CANCELLED");
    }

    /** The new phone refuses it although its day came while iam was read. */
    @Test
    void aPaymentWhoseDayCameIsStillRefusedForTheNewPhone() throws Exception {
        iam.meanwhile.set(() -> downstream.activate(onlyOrder()));
        String id = schedule("k-ahead-day-refused", NEW_PHONE, 50_000);
        processes.awaitEnded(id);
        assertThat(read(id).get("reasonCode").asString()).isEqualTo("COOLING_OFF_ACTIVE");
        assertThat(downstream.statusOf(id, "none")).isEqualTo("REJECTED");
    }

    /** Fail closed: a token that names no device, or a device iam does not know, is treated as bound now. */
    @Test
    void CO_302_anUnnamedOrUnknownDeviceIsTreatedAsNew() throws Exception {
        JsonNode none = pay("k-none", null, 50_000);
        assertThat(none.get("reasonCode").asString()).isEqualTo("COOLING_OFF_ACTIVE");
        assertThat(Instant.parse(none.get("opensAt").asString())).isAfter(Instant.now().plus(Duration.ofHours(11)));
        assertThat(pay("k-unknown", "dev_stranger", 50_000).get("reasonCode").asString()).isEqualTo("COOLING_OFF_ACTIVE");
    }
}
