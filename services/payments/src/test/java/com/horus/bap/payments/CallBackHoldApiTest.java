package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.payments.application.port.in.CallBackHoldUseCase;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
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
 * #304, D-105. Satish (C-1001) sends S$4,000.00 to a new payee, the scam score reaches the hold cut-off and the payment is held for a
 * call-back with S$4,000.00 reserved against his SG_FAST limit. The reservation stays until an operator releases or cancels the hold or
 * its time passes; every decision is in the append-only audit trail with the actor.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false",
        "payments.callback-hold.expiry-sweep=false"})
@AutoConfigureMockMvc
class CallBackHoldApiTest {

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
    /** Audit rows can never be deleted, so each test holds its own payment. */
    String payment;
    static final String OTHER = "pmt_01JD00000000000000000HOLD2";
    static final java.util.concurrent.atomic.AtomicInteger SEQ = new java.util.concurrent.atomic.AtomicInteger();
    static final String RESERVATION = "res_hold_0001";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired CallBackHoldUseCase holds;
    @Autowired com.horus.bap.payments.application.port.out.CallBackHoldStore store;

    @BeforeEach
    void clean() {
        payment = "pmt_01JD0000000000000000" + String.format("%06d", SEQ.incrementAndGet());
        jdbc.sql("DELETE FROM pay_idempotency").update();
        jdbc.sql("DELETE FROM pay_callback_hold").update();
        jdbc.sql("DELETE FROM pay_limit_reservation").update();
        jdbc.sql("DELETE FROM pay_limit_counter").update();
    }

    static RequestPostProcessor process(String tenant) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant).subject("payment-process-svc"))
                .authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.write"));
    }

    static RequestPostProcessor operator(String tenant, String who) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant).subject(who).claim("azp", "payments-operator")
                        .claim("preferred_username", who)
                        .claim("realm_access", java.util.Map.of("roles", java.util.List.of("payments-operator", "payments-ops-maker"))))
                .authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.callback-ops"));
    }

    /** Satish, a customer, holding the scope as if a realm mistake had given it to him: no operator role, names his customer. */
    static RequestPostProcessor customerWithScope(String tenant) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant).subject("u-satish").claim("customer_id", "C-1001").claim("azp", "payments-operator")
                        .claim("preferred_username", "satish"))
                .authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.callback-ops"));
    }

    /** The reservation S$4,000.00 against SG_FAST, 2 hours long: far shorter than the hold, as in real life. */
    private void reservation(String id, String payment, String tenant, boolean pinned) {
        jdbc.sql("""
                INSERT INTO pay_limit_counter (tenant_id, party_id, limit_type, business_date, currency, reserved_minor)
                VALUES (?, 'C-1001', 'SG_FAST', current_date, 'SGD', 400000) ON CONFLICT DO NOTHING""").params(tenant).update();
        jdbc.sql("""
                INSERT INTO pay_limit_reservation (tenant_id, reservation_id, reservation_key, payment_id, party_id, limit_type, business_date,
                    currency, amount_minor, limit_minor, status, expires_at, created_at, pinned_at)
                VALUES (?, ?, ?, ?, 'C-1001', 'SG_FAST', current_date, 'SGD', 400000, 5000000, 'RESERVED', ?, ?, ?)""")
                .params(tenant, id, payment, payment, Timestamp.from(Instant.now().plus(2, ChronoUnit.HOURS)), Timestamp.from(Instant.now()),
                        pinned ? Timestamp.from(Instant.now()) : null)
                .update();
    }

    private String openBody(String payment, Instant callBackBy, Instant expires) {
        return """
                {"paymentId":"%s","partyId":"C-1001","reservationId":"%s","amount":{"currency":"SGD","amountMinor":400000},
                 "score":80,"signals":["NEW_PAYEE","NEW_DEVICE","PAYEE_RISK_ELEVATED"],"callBackBy":"%s","holdExpiresAt":"%s"}"""
                .formatted(payment, RESERVATION, callBackBy, expires);
    }

    private ResultActions open(String key, String payment, Instant callBackBy, Instant expires) throws Exception {
        return mvc.perform(post("/api/v1/callback-holds").with(process("bank-a")).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(openBody(payment, callBackBy, expires)))
                .andExpect(openApi().isValid(SPEC));
    }

    private ResultActions decide(String what, String who, String tenant, String key, String payment, String body) throws Exception {
        return mvc.perform(post("/api/v1/callback-holds/" + payment + ":" + what).with(operator(tenant, who)).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(openApi().isValid(SPEC));
    }

    private String reservationStatus() {
        return jdbc.sql("SELECT status FROM pay_limit_reservation WHERE reservation_id = ?").param(RESERVATION).query(String.class).single();
    }

    private boolean reservationPinned() {
        return jdbc.sql("SELECT pinned_at IS NOT NULL FROM pay_limit_reservation WHERE reservation_id = ?").param(RESERVATION)
                .query(Boolean.class).single();
    }

    private List<Map<String, Object>> audit(String payment) {
        return jdbc.sql("SELECT action, actor, detail FROM pay_callback_hold_audit WHERE payment_id = ? ORDER BY audit_id")
                .param(payment).query().listOfRows();
    }

    private void expireNow(String payment) {
        jdbc.sql("UPDATE pay_callback_hold SET held_at = now() - interval '25 hours', call_back_by = now() - interval '21 hours', "
                + "hold_expires_at = now() - interval '1 hour' WHERE payment_id = ?").param(payment).update();
    }

    @Test
    void holdKeepsTheReservationPinnedSoTheTwoHourExpiryNeverFreesIt() throws Exception {
        reservation(RESERVATION, payment, "bank-a", false);
        Instant now = Instant.now();
        open("k-1", payment, now.plus(4, ChronoUnit.HOURS), now.plus(24, ChronoUnit.HOURS)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("HELD")).andExpect(jsonPath("$.score").doesNotExist())
                .andExpect(jsonPath("$.signals").doesNotExist());

        assertThat(reservationPinned()).isTrue();
        assertThat(audit(payment)).extracting(r -> r.get("action") + "/" + r.get("actor")).containsExactly("HELD/payment-process-svc");
    }

    @Test
    void replayWithTheSameKeyAnswersTheStoredHoldAndAuditsOnce() throws Exception {
        reservation(RESERVATION, payment, "bank-a", false);
        Instant now = Instant.now();
        Instant by = now.plus(4, ChronoUnit.HOURS);
        Instant exp = now.plus(24, ChronoUnit.HOURS);
        open("k-1", payment, by, exp).andExpect(status().isCreated());
        open("k-1", payment, by, exp).andExpect(status().isOk()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                .header().string("Idempotency-Replayed", "true"));
        // A second key for the same payment still answers the one hold.
        open("k-2", payment, by, exp).andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("HELD"));

        assertThat(audit(payment)).hasSize(1);
    }

    @Test
    void operatorReleaseKeepsTheReservationAndIsAuditedWithTheOperator() throws Exception {
        reservation(RESERVATION, payment, "bank-a", false);
        Instant now = Instant.now();
        open("k-1", payment, now.plus(4, ChronoUnit.HOURS), now.plus(24, ChronoUnit.HOURS)).andExpect(status().isCreated());

        decide("release", "ops-linh", "bank-a", "r-1", payment, "{\"reason\":\"Customer confirmed the payee by phone\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RELEASED"))
                .andExpect(jsonPath("$.decidedBy").value("ops-linh")).andExpect(jsonPath("$.score").value(80));

        assertThat(reservationStatus()).isEqualTo("RESERVED");
        assertThat(audit(payment)).extracting(r -> r.get("action") + "/" + r.get("actor"))
                .containsExactly("HELD/payment-process-svc", "RELEASED/ops-linh");
        // The same key answers the stored result; a new key finds a hold that is no longer HELD.
        decide("release", "ops-linh", "bank-a", "r-1", payment, "{\"reason\":\"Customer confirmed the payee by phone\"}").andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Idempotency-Replayed", "true"));
        decide("release", "ops-linh", "bank-a", "r-2", payment, "{}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CALLBACK_HOLD_STATE_CONFLICT"));
    }

    @Test
    void operatorCancelReleasesTheReservationInTheSameTransactionAndNeedsAReason() throws Exception {
        reservation(RESERVATION, payment, "bank-a", false);
        Instant now = Instant.now();
        open("k-1", payment, now.plus(4, ChronoUnit.HOURS), now.plus(24, ChronoUnit.HOURS)).andExpect(status().isCreated());

        decide("cancel", "ops-linh", "bank-a", "c-0", payment, "{}").andExpect(status().isUnprocessableEntity());
        assertThat(reservationStatus()).isEqualTo("RESERVED");

        decide("cancel", "ops-linh", "bank-a", "c-1", payment, "{\"reason\":\"Customer says they did not make this payment\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED")).andExpect(jsonPath("$.decidedBy").value("ops-linh"));

        assertThat(reservationStatus()).isEqualTo("RELEASED");
        assertThat(audit(payment)).extracting(r -> r.get("action") + "/" + r.get("actor"))
                .containsExactly("HELD/payment-process-svc", "CANCELLED/ops-linh");
        assertThat(audit(payment).get(1).get("detail")).isEqualTo("Customer says they did not make this payment");
    }

    @Test
    void settleExpiresAHoldPastItsTimeReleasesTheReservationAndNamesTheSystem() throws Exception {
        reservation(RESERVATION, payment, "bank-a", false);
        Instant now = Instant.now();
        open("k-1", payment, now.plus(4, ChronoUnit.HOURS), now.plus(24, ChronoUnit.HOURS)).andExpect(status().isCreated());

        mvc.perform(post("/api/v1/callback-holds/" + payment + ":settle").with(process("bank-a")).header("Idempotency-Key", "settle-key")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("HELD"));
        expireNow(payment);
        mvc.perform(post("/api/v1/callback-holds/" + payment + ":settle").with(process("bank-a")).header("Idempotency-Key", "settle-key")).andExpect(openApi().isValid(SPEC))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("EXPIRED"));

        assertThat(reservationStatus()).isEqualTo("RELEASED");
        assertThat(audit(payment)).extracting(r -> r.get("action") + "/" + r.get("actor"))
                .containsExactly("HELD/payment-process-svc", "EXPIRED/system:hold-expiry");
        // An operator cannot release what has expired, and settling again changes nothing.
        decide("release", "ops-linh", "bank-a", "r-9", payment, "{}").andExpect(status().isConflict());
        mvc.perform(post("/api/v1/callback-holds/" + payment + ":settle").with(process("bank-a")).header("Idempotency-Key", "settle-key")).andExpect(jsonPath("$.status").value("EXPIRED"));
        assertThat(audit(payment)).hasSize(2);
    }

    @Test
    void theSweepExpiresDueHoldsOfEveryTenantOnce() throws Exception {
        reservation(RESERVATION, payment, "bank-a", false);
        Instant now = Instant.now();
        open("k-1", payment, now.plus(4, ChronoUnit.HOURS), now.plus(24, ChronoUnit.HOURS)).andExpect(status().isCreated());
        expireNow(payment);

        assertThat(holds.expireDue(10)).isEqualTo(1);
        assertThat(holds.expireDue(10)).isZero();
        assertThat(reservationStatus()).isEqualTo("RELEASED");
        assertThat(audit(payment)).extracting(r -> r.get("action") + "/" + r.get("actor")).contains("EXPIRED/system:hold-expiry");
    }

    @Test
    void anotherTenantsOperatorSeesNothingAndCannotDecide() throws Exception {
        reservation(RESERVATION, payment, "bank-a", false);
        Instant now = Instant.now();
        open("k-1", payment, now.plus(4, ChronoUnit.HOURS), now.plus(24, ChronoUnit.HOURS)).andExpect(status().isCreated());

        decide("release", "ops-x", "bank-b", "r-1", payment, "{}").andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/callback-holds").with(operator("bank-b", "ops-x"))).andExpect(openApi().isValid(SPEC))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(0));
        mvc.perform(get("/api/v1/callback-holds").with(operator("bank-a", "ops-linh"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.data[0].paymentId").value(payment))
                .andExpect(jsonPath("$.data[0].amount.amountMinor").value(400000));
        mvc.perform(get("/api/v1/callback-holds/" + payment).with(operator("bank-a", "ops-linh"))).andExpect(openApi().isValid(SPEC))
                .andExpect(status().isOk());
        assertThat(audit(payment)).hasSize(1);
    }

    @Test
    void theProcessCannotDecideAndAnOperatorCannotOpen() throws Exception {
        reservation(RESERVATION, payment, "bank-a", false);
        Instant now = Instant.now();
        open("k-1", payment, now.plus(4, ChronoUnit.HOURS), now.plus(24, ChronoUnit.HOURS)).andExpect(status().isCreated());

        mvc.perform(post("/api/v1/callback-holds/" + payment + ":release").with(process("bank-a")).header("Idempotency-Key", "x")
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/callback-holds").with(process("bank-a"))).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/callback-holds").with(operator("bank-a", "ops-linh")).header("Idempotency-Key", "y")
                .contentType(MediaType.APPLICATION_JSON).content(openBody(OTHER, now.plusSeconds(60), now.plusSeconds(120))))
                .andExpect(status().isForbidden());
    }

    @Test
    void auditRowsCannotBeChangedDeletedOrTruncated() throws Exception {
        reservation(RESERVATION, payment, "bank-a", false);
        Instant now = Instant.now();
        open("k-1", payment, now.plus(4, ChronoUnit.HOURS), now.plus(24, ChronoUnit.HOURS)).andExpect(status().isCreated());

        assertThatThrownBy(() -> jdbc.sql("UPDATE pay_callback_hold_audit SET actor = 'someone'").update()).hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM pay_callback_hold_audit").update()).hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("TRUNCATE pay_callback_hold_audit").update()).hasMessageContaining("append-only");
        assertThat(audit(payment)).hasSize(1);
    }

    @Test
    void aHoldCannotExpireBeforeItIsHeldOrCallAfterItExpires() throws Exception {
        Instant now = Instant.now();
        mvc.perform(post("/api/v1/callback-holds").with(process("bank-a")).header("Idempotency-Key", "bad")
                .contentType(MediaType.APPLICATION_JSON).content(openBody(payment, now.plus(25, ChronoUnit.HOURS), now.plus(24, ChronoUnit.HOURS))))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(post("/api/v1/callback-holds").with(process("bank-a")).header("Idempotency-Key", "past")
                .contentType(MediaType.APPLICATION_JSON).content(openBody(payment, now.minusSeconds(120), now.minusSeconds(60))))
                .andExpect(status().isUnprocessableEntity());
    }

    @Test
    void aCustomerCannotListReleaseOrCancelEvenWithTheScope() throws Exception {
        reservation(RESERVATION, payment, "bank-a", false);
        Instant now = Instant.now();
        open("k-1", payment, now.plus(4, ChronoUnit.HOURS), now.plus(24, ChronoUnit.HOURS)).andExpect(status().isCreated());

        mvc.perform(get("/api/v1/callback-holds").with(customerWithScope("bank-a"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/callback-holds/" + payment).with(customerWithScope("bank-a"))).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/callback-holds/" + payment + ":release").with(customerWithScope("bank-a")).header("Idempotency-Key", "c-1")
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/callback-holds/" + payment + ":cancel").with(customerWithScope("bank-a")).header("Idempotency-Key", "c-2")
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"not reached\"}")).andExpect(status().isForbidden());
        assertThat(reservationStatus()).isEqualTo("RESERVED");
        assertThat(audit(payment)).hasSize(1);
    }

    @Test
    void aSignedInPersonWithoutTheOperatorRoleCannotDecide() throws Exception {
        reservation(RESERVATION, payment, "bank-a", false);
        Instant now = Instant.now();
        open("k-1", payment, now.plus(4, ChronoUnit.HOURS), now.plus(24, ChronoUnit.HOURS)).andExpect(status().isCreated());
        mvc.perform(post("/api/v1/callback-holds/" + payment + ":release").with(jwt()
                        .jwt(j -> j.claim("tenant_id", "bank-a").subject("ops-x").claim("azp", "payments-operator").claim("preferred_username", "ops-x"))
                        .authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.callback-ops")))
                .header("Idempotency-Key", "n-1").contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
    }

    @Test
    void anOperatorCannotDecideTheirOwnPayment() throws Exception {
        reservation(RESERVATION, payment, "bank-a", false);
        Instant now = Instant.now();
        // The hold's party is C-1001; an operator whose subject is that id is the party and is refused.
        open("k-1", payment, now.plus(4, ChronoUnit.HOURS), now.plus(24, ChronoUnit.HOURS)).andExpect(status().isCreated());
        decide("release", "C-1001", "bank-a", "own-1", payment, "{}").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("OPERATOR_IS_PARTY"));
        decide("cancel", "C-1001", "bank-a", "own-2", payment, "{\"reason\":\"x\"}").andExpect(status().isForbidden());
        assertThat(reservationStatus()).isEqualTo("RESERVED");
        assertThat(audit(payment)).hasSize(1);
        decide("release", "ops-linh", "bank-a", "own-3", payment, "{}").andExpect(status().isOk());
    }

    @Test
    void expiryUsesTheDatabaseClock() {
        Instant db = store.now();
        assertThat(Duration.between(db, Instant.now()).abs()).isLessThan(Duration.ofSeconds(30));
    }
}
