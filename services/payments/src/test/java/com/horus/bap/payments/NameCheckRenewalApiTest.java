package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.in.ControlUseCase;
import com.horus.bap.payments.application.port.in.KillSwitchUseCase;
import com.horus.bap.payments.application.port.in.LimitUseCase;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.port.out.CoreHolds;
import com.horus.bap.payments.application.port.out.KillSwitchStore;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.PaymentHub.Acknowledged;
import com.horus.bap.payments.application.port.out.PaymentHub.Instruction;
import com.horus.bap.payments.application.port.out.PaymentHub.ProxyFound;
import com.horus.bap.payments.domain.model.v2.HubStatus;
import com.horus.bap.payments.domain.model.v2.HubUpdate;
import com.horus.bap.payments.domain.model.v2.OrderStateV2;
import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The renewed name check of a released payment against a real PostgreSQL and the contract (#701). Satish (C-1001) pays SGD 50.00 by PayNow to
 * Tan Wei Ming at DBS; the check he confirmed ended while the payment was held.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false",
        "payments.v2.holds.pattern=B", "payments.v2.holds.release-interval=PT1H", "payments.proxy-lookup.renewal.pause=PT0.1S", "payments.proxy-lookup.renewal.window=PT3S"})
@AutoConfigureMockMvc
class NameCheckRenewalApiTest {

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
    static final String P1 = "pmt_01JD00000000000000000000R1";
    static final String MOBILE = "+6591234567";
    static final String HOLD = "hld_01JD00000000000000000000R1";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired OrderV2UseCase orders;
    @Autowired LimitUseCase limits;
    @Autowired ControlUseCase controls;
    @Autowired KillSwitchUseCase switches;
    @Autowired TransactionTemplate tx;
    @MockitoSpyBean OrderV2Store store;
    @MockitoSpyBean KillSwitchStore killSwitches;
    @MockitoBean PaymentHub hub;
    @MockitoBean CoreHolds holds;
    @MockitoBean com.horus.bap.payments.application.port.out.CustomerStepUp stepUp;

    private String lookup;

    @BeforeEach
    void anAuthorisedPaymentWhoseCheckHasEnded() throws Exception {
        jdbc.sql("ALTER TABLE pay_name_check_renewal DISABLE TRIGGER ALL").update();
        jdbc.sql("TRUNCATE pay_order, pay_idempotency, pay_outbox, pay_hub_inbox, pay_proxy_lookup, pay_proxy_lookup_budget, pay_callback_hold, "
                + "pay_held_payment_decision, pay_name_check_renewal, pay_step_up_use").update();
        jdbc.sql("ALTER TABLE pay_name_check_renewal ENABLE TRIGGER ALL").update();
        jdbc.sql("ALTER TABLE pay_control_audit DISABLE TRIGGER pay_control_audit_no_truncate").update();
        jdbc.sql("TRUNCATE pay_limit_counter, pay_limit_reservation, pay_payment_block, pay_payment_control, pay_control_audit, "
                + "pay_kill_switch_change, pay_kill_switch, pay_kill_switch_earlier_stop").update();
        jdbc.sql("ALTER TABLE pay_control_audit ENABLE TRIGGER pay_control_audit_no_truncate").update();
        when(holds.place(eq("bank-a"), eq(P1), anyString(), any(), any())).thenReturn(new CoreHolds.Placed(HOLD));
        String reservation = tx.execute(t -> limits.reserve(new LimitUseCase.Reserve("bank-a", "limit:" + P1, P1, "C-1001", "DAILY_TRANSFER", null,
                Money.ofMinor("SGD", 5_000), Money.ofMinor("SGD", 60_000), Instant.now().plus(30, ChronoUnit.MINUTES), "corr-1")))
                .reservation().reservationId();
        hubFinds("HUB-OLD", "Tan Wei Ming", "DBSSSGSG", "TAN W** M***");
        lookup = JsonPath.read(send("/api/v1/proxy-lookups", "r1", "{\"partyId\":\"C-1001\",\"method\":\"PAYNOW_MOBILE\",\"value\":\"" + MOBILE + "\"}")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.lookupId");
        send("/api/v2/payment-orders", "c1", """
                {"paymentId":"%s","paymentType":"SG_P2P","partyId":"C-1001",
                 "debtorAccount":{"accountId":"acc_01JD00000000000000000000A1","name":"Satish"},
                 "amount":{"currency":"SGD","amountMinor":5000},
                 "creditor":{"kind":"PROXY","method":"PAYNOW_MOBILE","value":"%s","proxyLookupId":"%s"},
                 "remittance":{"unstructured":"Dinner"},
                 "uetr":"7c9e6679-7425-40de-944b-e07fc1f90ae7","endToEndId":"E2E01JD00000000000000000000R1"}"""
                .formatted(P1, MOBILE, lookup)).andExpect(status().isCreated());
        send("/api/v1/proxy-lookups/" + lookup + ":confirm", "k1", null).andExpect(status().isOk());
        send(order(":validate"), "v1", "{\"creditorDisplayName\":\"TAN W** M***\"}").andExpect(status().isOk());
        send(order(":request-authorisation"), "ra1", "{}").andExpect(status().isOk());
        org.mockito.Mockito.when(stepUp.consume(anyString(), anyString(), anyString(), anyString(), anyString(), org.mockito.ArgumentMatchers.anyMap()))
                .thenReturn(new com.horus.bap.payments.application.port.out.CustomerStepUp.Consumed("sup_" + P1, "PASSKEY", Instant.now()));
        send(order(":sign"), "sg1", "{\"stepUpToken\":\"sut_newpayeenewpayeenewpayeenewpayeenew00000\"}").andExpect(status().isOk());
        send(order(":authorise"), "a1", "{\"limitReservationId\":\"" + reservation + "\"}").andExpect(status().isOk());
        jdbc.sql("UPDATE pay_proxy_lookup SET expires_at = now() - interval '1 hour'").update();
        hubFinds("HUB-NEW", "TAN WEI MING", "DBSSSGSG", "TAN W** M***");
        when(hub.submit(anyString(), any())).thenReturn(new Acknowledged(
                new HubUpdate(HubStatus.ACCP, "HUB-77", null, null, Instant.now(), 1L, null)));
    }

    // ---- steps -------------------------------------------------------------------------------------------------------

    private void hubFinds(String reference, String name, String bank, String masked) {
        org.mockito.Mockito.doReturn(new ProxyFound(reference, masked, bank, Instant.now().plus(10, ChronoUnit.MINUTES), name))
                .when(hub).lookupProxy("bank-a", "MOBILE", MOBILE);
    }

    private static RequestPostProcessor token(String tenant, String... scopes) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant))
                .authorities(java.util.Arrays.stream(scopes).map(SimpleGrantedAuthority::new).toArray(SimpleGrantedAuthority[]::new));
    }

    private static final RequestPostProcessor SERVICE = token("bank-a", "SCOPE_svc:payments.write", "SCOPE_svc:payments.read");

    private static String order(String op) {
        return "/api/v2/payment-orders/" + P1 + op;
    }

    private ResultActions send(String url, String key, String body) throws Exception {
        var req = post(url).with(SERVICE).header("Idempotency-Key", key);
        return mvc.perform(body == null ? req : req.contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions submit(String key) throws Exception {
        return send(order(":submit-to-hub"), key, null);
    }

    private void callBack(String tenant, String party, String status) {
        jdbc.sql("DELETE FROM pay_callback_hold").update();
        jdbc.sql("INSERT INTO pay_callback_hold (tenant_id, payment_id, party_id, currency, amount_minor, score, status, held_at, call_back_by, "
                + "hold_expires_at, decided_at, decided_by) VALUES (?, ?, ?, 'SGD', 5000, 80, ?, now() - interval '2 hours', now(), "
                + "now() + interval '1 hour', now(), 'aisha')").params(tenant, P1, party, status).update();
    }

    private void decision(String outcome, String status) {
        boolean decided = "APPROVED".equals(status);
        jdbc.sql("DELETE FROM pay_held_payment_decision").update();
        jdbc.sql("INSERT INTO pay_held_payment_decision (tenant_id, decision_id, payment_id, outcome, status, reason, proposed_by, "
                + "proposed_by_name, proposed_by_linked, proposed_at, decided_by, decided_by_name, decided_at, held_at, hold_ends_at, version) "
                + "VALUES ('bank-a', 'hpd_1', ?, ?, ?, 'Papers seen', 'aisha', 'aisha', '', now(), ?, ?, "
                + "CASE WHEN ? THEN now() END, now(), now() + interval '1 hour', 1)")
                .params(P1, outcome, status, decided ? "daniel" : null, decided ? "daniel" : null, !"PENDING_APPROVAL".equals(status)).update();
    }

    private List<String> renewals() {
        return jdbc.sql("SELECT outcome || ' ' || coalesce(reason, '-') || ' ' || old_reference || ' ' || coalesce(new_reference, '-') "
                + "FROM pay_name_check_renewal ORDER BY at").query(String.class).list();
    }

    private ResultActions read(RequestPostProcessor who) throws Exception {
        return mvc.perform(get("/api/v1/proxy-lookups/" + lookup).with(who)).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC));
    }

    // ---- released or not ---------------------------------------------------------------------------------------------

    @Test
    void aPaymentReleasedAfterACallIsSentToTheComparedReference() throws Exception {
        callBack("bank-a", "C-1001", "RELEASED");
        boolean[] open = {false};
        when(hub.lookupProxy("bank-a", "MOBILE", MOBILE)).thenAnswer(i -> {
            open[0] = TransactionSynchronizationManager.isActualTransactionActive();
            return new ProxyFound("HUB-NEW", "TAN W** M***", "DBSSSGSG", Instant.now().plus(10, ChronoUnit.MINUTES), "TAN WEI MING");
        });
        String before = jdbc.sql("SELECT (to_jsonb(l) - 'hub_lookup_id' - 'expires_at')::text FROM pay_proxy_lookup l").query(String.class).single();

        String body = submit("s1").andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.status").value("ROUTED"))
                .andReturn().getResponse().getContentAsString();

        ArgumentCaptor<Instruction> sent = ArgumentCaptor.forClass(Instruction.class);
        verify(hub).submit(eq("bank-a"), sent.capture());
        assertThat(sent.getValue().proxyLookupId()).isEqualTo("HUB-NEW");
        assertThat(open[0]).isFalse();
        assertThat(renewals()).containsExactly("RENEWED - HUB-OLD HUB-NEW");
        assertThat(jdbc.sql("SELECT (to_jsonb(l) - 'hub_lookup_id' - 'expires_at')::text FROM pay_proxy_lookup l").query(String.class).single())
                .isEqualTo(before);
        assertThat(body).doesNotContainIgnoringCase("Tan Wei Ming");
        assertThat(jdbc.sql("SELECT to_jsonb(r)::text FROM pay_name_check_renewal r").query(String.class).single())
                .doesNotContainIgnoringCase("Tan").doesNotContain("91234567");
    }

    @Test
    void aPaymentLetGoByTwoPeopleIsSent() throws Exception {
        decision("RELEASE", "APPROVED");

        submit("s1").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ROUTED"));

        assertThat(renewals()).hasSize(1);
    }

    @Test
    void nothingElseCountsAsReleased() throws Exception {
        for (Runnable state : List.<Runnable>of(() -> { }, () -> decision("RELEASE", "PENDING_APPROVAL"), () -> decision("RELEASE", "LAPSED"),
                () -> decision("REFUSE", "APPROVED"), () -> callBack("bank-a", "C-1001", "HELD"), () -> callBack("bank-a", "C-1001", "CANCELLED"),
                () -> callBack("bank-a", "C-1001", "EXPIRED"), () -> callBack("bank-b", "C-1001", "RELEASED"),
                () -> callBack("bank-a", "C-2002", "RELEASED"))) {
            state.run();
            read(SERVICE).andExpect(jsonPath("$.renewable").doesNotExist());
        }
        submit("s1").andExpect(status().isConflict());
        verify(hub, never()).submit(anyString(), any());
        assertThat(renewals()).isEmpty();
    }

    @Test
    void renewableIsForTheBanksServicesOnly() throws Exception {
        decision("RELEASE", "APPROVED");

        read(SERVICE).andExpect(jsonPath("$.renewable").value(true));
        read(token("bank-a", "SCOPE_svc:payments.customer.read")).andExpect(jsonPath("$.renewable").doesNotExist());
        read(token("bank-a", "SCOPE_svc:payments.customer.read", "SCOPE_svc:payments.read")).andExpect(jsonPath("$.renewable").doesNotExist());

        jdbc.sql("UPDATE pay_proxy_lookup SET payee_name_registered = NULL").update();
        read(SERVICE).andExpect(jsonPath("$.renewable").value(false));
    }

    // ---- refusals ----------------------------------------------------------------------------------------------------

    @Test
    void anotherPayeeFailsThePaymentWithOneTextAndNoReason() throws Exception {
        decision("RELEASE", "APPROVED");
        hubFinds("HUB-NEW", "Tan Wei Min", "DBSSSGSG", "TAN W** M***");

        String body = submit("s1").andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.status").value("FAILED"))
                .andReturn().getResponse().getContentAsString();

        String events = jdbc.sql("SELECT string_agg(to_jsonb(o)::text, ' ') FROM pay_outbox o").query(String.class).single();
        assertThat(body).contains("PROXY_LOOKUP_EXPIRED", "The name check timed out. Nothing was sent. Check the name again.")
                .doesNotContain("PAYEE_CHANGED", "Tan Wei Min");
        assertThat(events).contains("payments.order.failed.v2", "PROXY_LOOKUP_EXPIRED").doesNotContain("PAYEE_CHANGED", "Tan Wei Min");
        assertThat(renewals()).containsExactly("REFUSED PAYEE_CHANGED HUB-OLD -");
        assertNothingSentAndAllGivenBackOnce();
    }

    /** SGD 50.00 of the daily limit and the hold in the core come back once, also when the call is repeated. */
    private void assertNothingSentAndAllGivenBackOnce() throws Exception {
        submit("s1").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"));
        verify(hub, never()).submit(anyString(), any());
        assertThat(renewals()).hasSize(1);
        assertThat(jdbc.sql("SELECT status FROM pay_limit_reservation").query(String.class).single()).isEqualTo("RELEASED");
        assertThat(limits.getCounter("bank-a", "C-1001", "DAILY_TRANSFER", null, "SGD").reserved().minorUnits()).isZero();
        assertThat(orders.releaseHolds(10)).isEqualTo(1);
        assertThat(orders.releaseHolds(10)).isZero();
        verify(holds, times(1)).release("bank-a", HOLD, P1);
        assertThat(jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.order.failed.v2'").query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.order.compensated.v2'").query(Integer.class).single())
                .isEqualTo(1);
    }

    @Test
    void aHubThatStaysDownFailsThePaymentAfterThreeQuestions() throws Exception {
        decision("RELEASE", "APPROVED");
        when(hub.lookupProxy("bank-a", "MOBILE", MOBILE)).thenThrow(new PaymentHub.HubDown("down", null));

        submit("s1").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"));

        assertThat(renewals()).containsExactly("REFUSED TRIES_USED HUB-OLD -");
        // one when the customer looked the name up, three for the renewal
        verify(hub, times(4)).lookupProxy("bank-a", "MOBILE", MOBILE);
        verify(hub, never()).submit(anyString(), any());
    }

    // ---- one submission ----------------------------------------------------------------------------------------------

    @Test
    void twoSendsAtOnceMakeOneSubmission() throws Exception {
        decision("RELEASE", "APPROVED");
        CountDownLatch both = new CountDownLatch(2);
        doAnswer(i -> {
            both.countDown();
            both.await(5, TimeUnit.SECONDS);
            return new ProxyFound("HUB-NEW", "TAN W** M***", "DBSSSGSG", Instant.now().plus(10, ChronoUnit.MINUTES), "Tan Wei Ming");
        }).when(hub).lookupProxy("bank-a", "MOBILE", MOBILE);

        List<CompletableFuture<Integer>> sends = java.util.stream.Stream.of("s1", "s2").map(k -> CompletableFuture.supplyAsync(() -> {
            try {
                return submit(k).andReturn().getResponse().getStatus();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        })).toList();

        assertThat(sends.stream().map(CompletableFuture::join).toList()).containsExactlyInAnyOrder(200, 409);
        verify(hub, times(1)).submit(anyString(), any());
        assertThat(renewals()).containsExactly("RENEWED - HUB-OLD HUB-NEW");
    }

    @Test
    void afterNothingWasSentTheSameReferenceIsUsedAgain() throws Exception {
        decision("RELEASE", "APPROVED");
        when(hub.submit(anyString(), any())).thenReturn(new PaymentHub.Unavailable("down")).thenReturn(new Acknowledged(
                new HubUpdate(HubStatus.ACCP, "HUB-77", null, null, Instant.now(), 1L, null)));

        submit("s1").andExpect(status().isServiceUnavailable());
        hubFinds("HUB-THIRD", "Lim Mei Ling", "OCBCSGSG", "LIM M** L***");
        submit("s2").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ROUTED"));

        ArgumentCaptor<Instruction> sent = ArgumentCaptor.forClass(Instruction.class);
        verify(hub, times(2)).submit(anyString(), sent.capture());
        assertThat(sent.getAllValues()).extracting(Instruction::proxyLookupId).containsExactly("HUB-NEW", "HUB-NEW");
        assertThat(renewals()).hasSize(1);
    }

    @Test
    void anUnknownResultIsNeverSentAgain() throws Exception {
        decision("RELEASE", "APPROVED");
        when(hub.submit(anyString(), any())).thenReturn(new PaymentHub.Unconfirmed("no answer"));

        submit("s1").andExpect(status().isOk());
        submit("s2").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PAYMENT_ALREADY_SUBMITTED"));

        verify(hub, times(1)).submit(anyString(), any());
    }

    /** A stop set through its own service after the hub answered and before the claim (#701). */
    @ParameterizedTest
    @ValueSource(strings = {"CUSTOMER_BLOCKED", "TYPE_SWITCHED_OFF_FOR_ALL", "CUSTOMER_FROZEN"})
    void aStopSetWhileTheHubIsAskedKeepsThePaymentFromBeingSent(String stop) throws Exception {
        decision("RELEASE", "APPROVED");
        doAnswer(i -> {
            stop(stop);
            return new ProxyFound("HUB-NEW", "TAN W** M***", "DBSSSGSG", Instant.now().plus(10, ChronoUnit.MINUTES), "Tan Wei Ming");
        }).when(hub).lookupProxy("bank-a", "MOBILE", MOBILE);

        String body = submit("s1").andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.status").value("FAILED"))
                .andReturn().getResponse().getContentAsString();

        String failed = jdbc.sql("SELECT to_jsonb(o)::text FROM pay_outbox o WHERE event_type = 'payments.order.failed.v2'").query(String.class).single();
        assertThat(body).contains("PROXY_LOOKUP_EXPIRED", "The name check timed out. Nothing was sent. Check the name again.");
        for (String text : List.of(body, failed)) {
            assertThat(text).doesNotContain("STOPPED", "PAYMENT_BLOCKED", "PAYMENT_TYPE_SUSPENDED", "DIGITAL_PAYMENTS_FROZEN");
        }
        assertThat(renewals()).containsExactly("REFUSED PAYMENTS_STOPPED HUB-OLD HUB-NEW");
        assertThat(jdbc.sql("SELECT hub_lookup_id FROM pay_proxy_lookup").query(String.class).single()).isEqualTo("HUB-OLD");
        assertNothingSentAndAllGivenBackOnce();
    }

    private void stop(String stop) {
        tx.executeWithoutResult(t -> {
            switch (stop) {
                case "CUSTOMER_BLOCKED" -> controls.blockCustomer(new ControlUseCase.CreateBlock("bank-a", "C-1001", null, "Reported by the branch",
                        null, "aisha", "corr-1", "Aisha", "S*****", 600L));
                case "TYPE_SWITCHED_OFF_FOR_ALL" -> {
                    var change = switches.propose(new KillSwitchUseCase.Propose("bank-a", "SG_P2P", true, "Hub outage", "aisha", "corr-1"));
                    switches.approve(new KillSwitchUseCase.Approve("bank-a", change.changeId(), 1, "daniel", "corr-1"));
                }
                case "CUSTOMER_FROZEN" -> controls.setKillSwitch(new ControlUseCase.SetKillSwitch("bank-a", "C-1001", 0, true, "Lost phone",
                        "customer:C-1001", "corr-1"));
                default -> throw new IllegalArgumentException(stop);
            }
        });
    }

    @Test
    void controlsThatCannotBeReadSendNothingAndTheNextCallSends() throws Exception {
        decision("RELEASE", "APPROVED");
        doThrow(new IllegalStateException("db down")).when(killSwitches).listSwitches("bank-a");

        submit("s1").andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("PAYMENT_CONTROLS_UNAVAILABLE"));

        verify(hub, never()).submit(anyString(), any());
        assertThat(renewals()).isEmpty();
        doCallRealMethod().when(killSwitches).listSwitches("bank-a");
        submit("s1").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ROUTED"));
        verify(hub, times(1)).submit(anyString(), any());
    }

    /** The claim is rolled back after the renewal was written: the hub's answer is lost, only the tries stay counted. */
    @Test
    void aClaimThatRollsBackAsksAgainAndSendsOnce() {
        decision("RELEASE", "APPROVED");
        doThrow(new IllegalStateException("connection lost")).doCallRealMethod().when(store).update(any());

        assertThatThrownBy(() -> orders.submitToHub("bank-a", P1, "s1", "corr-1")).hasMessageContaining("connection lost");

        verify(hub, never()).submit(anyString(), any());
        assertThat(renewals()).isEmpty();
        assertThat(jdbc.sql("SELECT hub_lookup_id FROM pay_proxy_lookup").query(String.class).single()).isEqualTo("HUB-OLD");

        assertThat(orders.submitToHub("bank-a", P1, "s1", "corr-1").order().status()).isEqualTo(OrderStateV2.ROUTED);

        verify(hub, times(1)).submit(anyString(), any());
        verify(hub, times(3)).lookupProxy("bank-a", "MOBILE", MOBILE); // the customer's own check, then one for each call
        assertThat(renewals()).containsExactly("RENEWED - HUB-OLD HUB-NEW");
    }

    @Test
    void aRenewalRowIsNeverChangedAndThereIsOnlyOne() throws Exception {
        decision("RELEASE", "APPROVED");
        submit("s1").andExpect(status().isOk());

        for (String sql : List.of("UPDATE pay_name_check_renewal SET reason = 'x'", "DELETE FROM pay_name_check_renewal",
                "TRUNCATE pay_name_check_renewal")) {
            assertThatThrownBy(() -> jdbc.sql(sql).update()).hasMessageContaining("append-only");
        }
        assertThatThrownBy(() -> jdbc.sql("INSERT INTO pay_name_check_renewal SELECT tenant_id, 'ncr_2', payment_id, lookup_id, 's9', outcome, "
                + "reason, old_reference, new_reference, old_expires_at, new_expires_at, at FROM pay_name_check_renewal").update())
                .hasMessageContaining("pay_name_check_renewal_once");
    }
}
