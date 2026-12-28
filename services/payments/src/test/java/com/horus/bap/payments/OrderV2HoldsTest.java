package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.payments.adapter.in.kafka.HubEventConsumer;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.port.out.CoreHolds;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.PaymentHub.Acknowledged;
import com.horus.bap.payments.application.port.out.PaymentHub.Instruction;
import com.horus.bap.payments.application.port.out.PaymentHub.Refused;
import com.horus.bap.payments.application.port.out.PaymentHub.StatusAnswer;
import com.horus.bap.payments.application.port.out.PaymentHub.Unavailable;
import com.horus.bap.payments.application.port.out.PaymentHub.Unconfirmed;
import com.horus.bap.payments.domain.model.v2.HubStatus;
import com.horus.bap.payments.domain.model.v2.HubUpdate;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import org.springframework.transaction.support.TransactionTemplate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

/**
 * Channel holds under pattern B (D-080, #277): payments places the hold at authorisation and releases it when the order fails
 * or when the hub accepted the order without consuming the hold.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false",
        "payments.v2.holds.pattern=B", "payments.v2.holds.release-interval=PT1H"})
@AutoConfigureMockMvc
class OrderV2HoldsTest {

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
    static final String P1 = "pmt_01JD00000000000000000000V1";
    static final String LIM = "lim_01JD00000000000000000000V1";
    static final String E2E = "E2E01JD00000000000000000000V1";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired OrderV2UseCase orders;
    @Autowired ObjectMapper json;
    @Autowired OrderV2Store store;
    @Autowired TransactionTemplate tx;
    @MockitoBean PaymentHub hub;
    @MockitoBean CoreHolds holds;
    @MockitoBean com.horus.bap.payments.application.port.out.CoreAccounts core;

    @BeforeEach
    void clean() {
        // both accounts are his own: the core names him as their owner
        for (String account : java.util.List.of("100-200001-1", "0123456789")) {
            org.mockito.Mockito.when(core.facts("bank-a", account)).thenReturn(java.util.Optional.of(
                    new com.horus.bap.payments.domain.model.AccountFacts(account, "C-1001", "EVERYDAY", "SGD", "ACTIVE", java.util.List.of())));
        }
        jdbc.sql("TRUNCATE pay_order, pay_idempotency, pay_outbox, pay_hub_inbox").update();
    }

    static RequestPostProcessor service(String tenant) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant)).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.write"),
                new SimpleGrantedAuthority("SCOPE_svc:payments.read"));
    }

    /** SGD 250.00 from Tan Wei Ming's savings account to his own current account (OWN_TRANSFER, INSTANT at the hub). */
    static String ownTransfer() {
        return """
                {"paymentId":"%s","paymentType":"OWN_TRANSFER","partyId":"C-1001",
                 "debtorAccount":{"accountId":"100-200001-1","name":"Tan Wei Ming"},
                 "amount":{"currency":"SGD","amountMinor":25000},
                 "creditor":{"kind":"ACCOUNT","accountNumber":"0123456789"},
                 "remittance":{"unstructured":"Savings to current"},
                 "uetr":"7c9e6679-7425-40de-944b-e07fc1f90ae7","endToEndId":"%s"}""".formatted(P1, E2E);
    }

    private ResultActions call(String op, String key, String body) throws Exception {
        var req = post("/api/v2/payment-orders/" + P1 + op).with(service("bank-a")).header("Idempotency-Key", key);
        if (body != null) {
            req = req.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(req).andExpect(openApi().isValid(SPEC));
    }

    private void authorised() throws Exception {
        mvc.perform(post("/api/v2/payment-orders").with(service("bank-a")).header("Idempotency-Key", "c1")
                        .contentType(MediaType.APPLICATION_JSON).content(ownTransfer()))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("INITIATED"))
                .andExpect(jsonPath("$.debtorAccount.name").doesNotExist())
                .andExpect(jsonPath("$.projectedDailyTotal.amountMinor").value(25000));
        call(":validate", "v1", "{\"creditorDisplayName\":\"T** W** M***\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("VALIDATED"));
        call(":authorise", "a1", "{\"limitReservationId\":\"" + LIM + "\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AUTHORISED"));
    }

    private static HubUpdate update(HubStatus s, long sequence) {
        return new HubUpdate(s, "HUB-77", null, null, Instant.parse("2026-12-09T02:00:00Z"), sequence, null);
    }

    private String hubEvent(String id, String status, long sequence) {
        return """
                {"specversion":"1.0","id":"%s","type":"payment-hub.payment.%s","tenantid":"bank-a","correlationid":"corr-1",
                 "data":{"paymentId":"%s","endToEndId":"%s","hubStatus":"%s","hubReference":"HUB-77","hubSequence":%d,
                 "statusAt":"2026-12-09T02:00:05Z"}}""".formatted(id, status.toLowerCase(), P1, E2E, status, sequence);
    }

    private int events(String type) {
        return jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type = ?").param(type).query(Integer.class).single();
    }

    @Test
    void holdIsPlacedAtAuthorisationAndReleasedWhenTheHubDidNotConsumeIt() throws Exception {
        when(holds.place(eq("bank-a"), eq(P1), eq("100-200001-1"), any(), any()))
                .thenReturn(new CoreHolds.Placed("hld_01JD00000000000000000000H1"));
        authorised();
        mvc.perform(get("/api/v2/payment-orders/" + P1).with(service("bank-a"))).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.holdReference").value("hld_01JD00000000000000000000H1"));
        when(hub.submit(eq("bank-a"), any())).thenReturn(new Acknowledged(new HubUpdate(HubStatus.ACCP, "HUB-77", null, null,
                Instant.parse("2026-12-09T02:00:00Z"), 1L, false)));
        call(":submit-to-hub", "s1", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ROUTED"));
        ArgumentCaptor<Instruction> sent = ArgumentCaptor.forClass(Instruction.class);
        verify(hub).submit(eq("bank-a"), sent.capture());
        assertThat(sent.getValue().holdReference()).isEqualTo("hld_01JD00000000000000000000H1");

        assertThat(orders.releaseHolds(10)).isEqualTo(1);
        verify(holds).release("bank-a", "hld_01JD00000000000000000000H1", P1);
        assertThat(orders.releaseHolds(10)).isZero();
    }

    @Test
    void consumedHoldStaysWithTheHub() throws Exception {
        when(holds.place(eq("bank-a"), eq(P1), anyString(), any(), any())).thenReturn(new CoreHolds.Placed("hld_01JD00000000000000000000H2"));
        authorised();
        when(hub.submit(eq("bank-a"), any())).thenReturn(new Acknowledged(new HubUpdate(HubStatus.ACCP, "HUB-77", null, null,
                Instant.parse("2026-12-09T02:00:00Z"), 1L, true)));
        call(":submit-to-hub", "s1", null).andExpect(status().isOk());
        assertThat(orders.releaseHolds(10)).isZero();
    }

    @Test
    void holdIsReleasedWhenTheHubRefuses() throws Exception {
        when(holds.place(eq("bank-a"), eq(P1), anyString(), any(), any())).thenReturn(new CoreHolds.Placed("hld_01JD00000000000000000000H3"));
        authorised();
        when(hub.submit(eq("bank-a"), any())).thenReturn(new Refused("HUB_REJECTED", "Account closed", "AC04", null));
        call(":submit-to-hub", "s1", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"));
        assertThat(events("payments.order.compensated.v2")).as("the hold still waits for release").isZero();
        assertThat(orders.releaseHolds(10)).isEqualTo(1);
        verify(holds).release("bank-a", "hld_01JD00000000000000000000H3", P1);
        assertThat(events("payments.order.compensated.v2")).isEqualTo(1);
    }

    /** #286: two replicas release the same hold after a lease lapses and a late hub refusal arrives; compensated.v2 stays at one. */
    @Test
    void aReplayedHoldReleaseCompensatesTheOrderOnce() throws Exception {
        when(holds.place(eq("bank-a"), eq(P1), anyString(), any(), any())).thenReturn(new CoreHolds.Placed("hld_01JD00000000000000000000H5"));
        authorised();
        when(hub.submit(eq("bank-a"), any())).thenReturn(new Refused("HUB_REJECTED", "Account closed", "AC04", null));
        call(":submit-to-hub", "s1", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"));

        // The first replica's core call is slow: its lease lapses and a second replica claims and releases the same hold.
        AtomicInteger calls = new AtomicInteger();
        doAnswer(inv -> {
            if (calls.incrementAndGet() == 1) {
                jdbc.sql("UPDATE pay_order SET hold_release_until = now() - interval '1 minute' WHERE payment_id = ?").param(P1).update();
                assertThat(orders.releaseHolds(10)).isEqualTo(1);
            }
            return null;
        }).when(holds).release("bank-a", "hld_01JD00000000000000000000H5", P1);
        assertThat(orders.releaseHolds(10)).isEqualTo(1);
        assertThat(orders.releaseHolds(10)).isZero();
        new HubEventConsumer(orders, json).handle(hubEvent("evt-9", "RJCT", 9));

        verify(holds, times(2)).release("bank-a", "hld_01JD00000000000000000000H5", P1);
        assertThat(events("payments.order.compensated.v2")).isEqualTo(1);
        assertThat(events("payments.order.failed.v2")).isEqualTo(1);
    }

    @Test
    void refusedHoldAnswersInsufficientFundsAndLeavesTheOrderValidated() throws Exception {
        when(holds.place(eq("bank-a"), eq(P1), anyString(), any(), any()))
                .thenReturn(new CoreHolds.Insufficient("INSUFFICIENT_FUNDS", "Available balance is below SGD 250.00"));
        mvc.perform(post("/api/v2/payment-orders").with(service("bank-a")).header("Idempotency-Key", "c1")
                .contentType(MediaType.APPLICATION_JSON).content(ownTransfer())).andExpect(status().isCreated());
        call(":validate", "v1", "{}").andExpect(status().isOk());
        call(":authorise", "a1", "{\"limitReservationId\":\"" + LIM + "\"}").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_FUNDS"));
        mvc.perform(get("/api/v2/payment-orders/" + P1).with(service("bank-a"))).andExpect(jsonPath("$.status").value("VALIDATED"));
    }

    @Test
    void aHoldRefusedBecauseLiensHoldTheMoneyAnswersFundsLocked() throws Exception {
        when(holds.place(eq("bank-a"), eq(P1), anyString(), any(), any()))
                .thenReturn(new CoreHolds.Insufficient("FUNDS_LOCKED", "The balance covers the amount, but active liens hold the money."));
        mvc.perform(post("/api/v2/payment-orders").with(service("bank-a")).header("Idempotency-Key", "c1")
                .contentType(MediaType.APPLICATION_JSON).content(ownTransfer())).andExpect(status().isCreated());
        call(":validate", "v1", "{}").andExpect(status().isOk());
        call(":authorise", "a1", "{\"limitReservationId\":\"" + LIM + "\"}").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("FUNDS_LOCKED"));
        mvc.perform(get("/api/v2/payment-orders/" + P1).with(service("bank-a"))).andExpect(jsonPath("$.status").value("VALIDATED"));
    }

    @Test
    void twoReplicasNeverClaimTheSameHoldToRelease() throws Exception {
        // Given a failed order whose hold must be released
        when(holds.place(eq("bank-a"), eq(P1), anyString(), any(), any())).thenReturn(new CoreHolds.Placed("hld_01JD00000000000000000000H4"));
        authorised();
        when(hub.submit(eq("bank-a"), any())).thenReturn(new Refused("HUB_REJECTED", "Account closed", "AC04", null));
        call(":submit-to-hub", "s1", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"));
        Instant now = Instant.now();
        Instant lease = now.plus(Duration.ofMinutes(1));

        // When replica 1 claims it and is still inside its claim transaction
        CountDownLatch claimed = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        CompletableFuture<List<PaymentOrderV2>> replica1 = CompletableFuture.supplyAsync(() -> tx.execute(s -> {
            List<PaymentOrderV2> rows = store.claimHoldsToRelease(10, now, lease);
            claimed.countDown();
            try {
                done.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return rows;
        }));
        assertThat(claimed.await(10, TimeUnit.SECONDS)).isTrue();
        List<PaymentOrderV2> replica2 = tx.execute(s -> store.claimHoldsToRelease(10, now, lease));
        done.countDown();

        // Then replica 2 skips the locked row instead of waiting or taking it too
        assertThat(replica1.get(10, TimeUnit.SECONDS)).extracting(PaymentOrderV2::paymentId).containsExactly(P1);
        assertThat(replica2).isEmpty();

        // And after the commit the lease keeps it away until the lease passes
        List<PaymentOrderV2> withinLease = tx.execute(s -> store.claimHoldsToRelease(10, now.plusSeconds(30), lease.plusSeconds(30)));
        List<PaymentOrderV2> afterLease = tx.execute(s -> store.claimHoldsToRelease(10, lease.plusSeconds(1), lease.plusSeconds(61)));
        assertThat(withinLease).isEmpty();
        assertThat(afterLease).extracting(PaymentOrderV2::paymentId).containsExactly(P1);
    }
}
