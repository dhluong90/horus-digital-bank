package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.payments.application.port.out.CustomerStepUp;
import com.horus.bap.payments.application.port.out.CustomerStepUp.Consumed;
import com.horus.bap.payments.application.port.out.CustomerStepUp.Refused;
import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.adapter.in.kafka.MandateEventConsumer;
import com.horus.bap.payments.application.port.in.MandateNoticeUseCase;
import com.horus.bap.payments.application.port.out.MandateHub;
import com.horus.bap.payments.application.port.out.MandateHub.Changed;
import com.horus.bap.payments.application.port.out.MandateHub.Missing;
import com.horus.bap.payments.application.port.out.PaymentHub.HubTimeout;
import com.horus.bap.payments.domain.model.Mandate;
import com.horus.bap.payments.domain.model.Mandate.Status;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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

/**
 * PayNow registration (#295) against a real PostgreSQL and the OpenAPI contract, with iam, the hub, the customer service and the
 * core replaced at their ports. Satish (C-1001) links his mobile +6591234567 to savings account 100-200001-1.
 */
/**
 * GIRO direct debits (#313, #314) against a real PostgreSQL and the OpenAPI contract, with iam and the hub replaced at their ports.
 * Harbour Life Insurance asks Satish (C-1001) for at most SGD 500 a collection; he approves SGD 300, lowers, raises and cancels.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false"})
@AutoConfigureMockMvc
class MandateApiTest {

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
    static final String TOKEN = "sut_mandatestepupmandatestepupmandatestepup";
    static final String REF = "sup_01JZ00000000000000000000M1";
    /** The service reads the real clock, so the request's expiry is built from it and a day later: no date in the test can lapse. */
    static final Instant NOW = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
    static final Consumed CONSUMED = new Consumed(REF, "PASSKEY", NOW);

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired MandateNoticeUseCase notices;
    @Autowired tools.jackson.databind.ObjectMapper json;
    @MockitoBean CustomerStepUp iam;
    @MockitoBean MandateHub hub;

    /** Harbour Life Insurance asks Satish for at most SGD 500 a collection. */
    static Mandate mandate(String id, String customer, Status status, Long limitMinor) {
        return new Mandate(id, 1, status, customer, "100-200001-1", "B-INS-0042", "Harbour Life Insurance", "POL-8841",
                Money.ofMinor("SGD", 50000), limitMinor == null ? null : Money.ofMinor("SGD", limitMinor), NOW.minusSeconds(3600),
                NOW.plusSeconds(86400), null, null, false);
    }

    @BeforeEach
    void clean() {
        jdbc.sql("TRUNCATE pay_mandate_debit, pay_mandate_inbox, pay_mandate_cancelling, pay_idempotency, pay_outbox, pay_step_up_use, pay_alert").update();
        reset(iam, hub);
        when(iam.consume(anyString(), anyString(), anyString(), eq(TOKEN), anyString(), anyMap())).thenReturn(CONSUMED);
        when(hub.get("bank-a", "C-1001", "MND-1")).thenReturn(Optional.of(mandate("MND-1", "C-1001", Status.PENDING_APPROVAL, null)));
        when(hub.get("bank-a", "C-1002", "MND-1")).thenReturn(Optional.empty());
    }

    static RequestPostProcessor bffFor(String customer) {
        RequestPostProcessor token = jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payments.write"), new SimpleGrantedAuthority("SCOPE_svc:payments.read"),
                new SimpleGrantedAuthority("SCOPE_svc:on-behalf"));
        return request -> {
            request.addHeader("X-Customer-Id", customer);
            return token.postProcessRequest(request);
        };
    }

    private ResultActions call(String customer, String path, String key, String body) throws Exception {
        var req = post("/api/v1/mandates/MND-1:" + path).with(bffFor(customer)).header("Idempotency-Key", key);
        return mvc.perform(body == null ? req : req.contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(openApi().isValid(SPEC));
    }

    private static String limit(long minor, boolean token) {
        return "{\"perDebitLimit\":{\"currency\":\"SGD\",\"amountMinor\":" + minor + "}" + (token ? ",\"stepUpToken\":\"" + TOKEN + "\"" : "") + "}";
    }

    private int events(String type) {
        return jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type = ?").param(type).query(Integer.class).single();
    }

    @Test
    void satishApprovesAtSgd300SpendingHisStepUpOnceAndTheAuditEventCarriesItsReference() throws Exception {
        when(hub.approve(eq("bank-a"), anyString(), eq("C-1001"), eq("MND-1"), eq(Money.ofMinor("SGD", 30000))))
                .thenReturn(new Changed(mandate("MND-1", "C-1001", Status.ACTIVE, 30000L)));
        call("C-1001", "approve", "k-1", limit(30000, true)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.perDebitLimit.amountMinor").value(30000));
        ArgumentCaptor<Map<String, String>> binding = ArgumentCaptor.captor();
        verify(iam).consume(eq("bank-a"), eq("C-1001"), anyString(), eq(TOKEN), eq("MANDATE_APPROVE"), binding.capture());
        assertThat(binding.getValue()).containsEntry("mandateId", "MND-1").containsEntry("currency", "SGD").containsEntry("amountMinor", "30000");
        String event = jdbc.sql("SELECT payload::text FROM pay_outbox WHERE event_type = 'payments.mandate.approved.v1'").query(String.class).single();
        assertThat(event).contains(REF).doesNotContain(TOKEN).doesNotContain("POL-8841");

        call("C-1001", "approve", "k-1", limit(30000, true)).andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"));
        verify(iam, times(1)).consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap());
        verify(hub, times(1)).approve(anyString(), anyString(), anyString(), anyString(), any());
    }

    @Test
    void aLimitAboveTheRequestOrAnExpiredRequestSpendsNoStepUpAndNeverReachesTheHub() throws Exception {
        call("C-1001", "approve", "k-2", limit(60000, true)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("MANDATE_LIMIT_EXCEEDS_REQUEST"));
        when(hub.get("bank-a", "C-1001", "MND-1")).thenReturn(Optional.of(new Mandate("MND-1", 2, Status.EXPIRED, "C-1001", "100-200001-1",
                "B-INS-0042", "Harbour Life Insurance", null, Money.ofMinor("SGD", 50000), null, NOW.minusSeconds(900000), NOW.minusSeconds(300000),
                NOW.minusSeconds(300000), "EXPIRY", false)));
        call("C-1001", "approve", "k-3", limit(30000, true)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("MANDATE_REQUEST_EXPIRED"));
        verify(iam, never()).consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap());
        verify(hub, never()).approve(anyString(), anyString(), anyString(), anyString(), any());
    }

    @Test
    void anotherCustomersMandateIsNotFoundOnEveryRouteAndNothingIsSpent() throws Exception {
        mvc.perform(get("/api/v1/mandates/MND-1").with(bffFor("C-1002"))).andExpect(openApi().isValid(SPEC)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MANDATE_NOT_FOUND"));
        call("C-1002", "approve", "k-4", limit(30000, true)).andExpect(status().isNotFound());
        call("C-1002", "cancel", "k-5", "{\"stepUpToken\":\"" + TOKEN + "\"}").andExpect(status().isNotFound());
        // A hub that answers "missing" to a write (a race) is also 404, not a refusal that names an owner.
        when(hub.reject(anyString(), anyString(), eq("C-1001"), eq("MND-1"))).thenReturn(new Missing());
        call("C-1001", "reject", "k-6", null).andExpect(status().isNotFound());
        verify(iam, never()).consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap());
    }

    @Test
    void raisingTheLimitNeedsAStepUpAndLoweringDoesNot() throws Exception {
        when(hub.get("bank-a", "C-1001", "MND-1")).thenReturn(Optional.of(mandate("MND-1", "C-1001", Status.ACTIVE, 30000L)));
        call("C-1001", "set-limit", "k-7", limit(40000, false)).andExpect(status().isUnprocessableContent());
        verify(hub, never()).setLimit(anyString(), anyString(), anyString(), anyString(), any(), any());

        when(hub.setLimit(eq("bank-a"), anyString(), eq("C-1001"), eq("MND-1"), eq(Money.ofMinor("SGD", 20000)), eq(null)))
                .thenReturn(new Changed(mandate("MND-1", "C-1001", Status.ACTIVE, 20000L)));
        call("C-1001", "set-limit", "k-8", limit(20000, false)).andExpect(status().isOk()).andExpect(jsonPath("$.perDebitLimit.amountMinor").value(20000));
        verify(iam, never()).consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap());

        when(hub.setLimit(eq("bank-a"), anyString(), eq("C-1001"), eq("MND-1"), eq(Money.ofMinor("SGD", 40000)), eq(REF)))
                .thenReturn(new Changed(mandate("MND-1", "C-1001", Status.ACTIVE, 40000L)));
        call("C-1001", "set-limit", "k-9", limit(40000, true)).andExpect(status().isOk());
        verify(iam).consume(eq("bank-a"), eq("C-1001"), anyString(), eq(TOKEN), eq("MANDATE_LIMIT_RAISE"), anyMap());
        assertThat(events("payments.mandate.limit-changed.v1")).isEqualTo(2);
    }

    @Test
    void aRefusedStepUpAndAStepUpAlreadyUsedForAnotherDirectDebitStopTheChangeBeforeTheHub() throws Exception {
        when(iam.consume(anyString(), anyString(), anyString(), eq("sut_bad"), anyString(), anyMap())).thenReturn(new Refused("STEP_UP_NOT_FOUND"));
        call("C-1001", "approve", "k-10", limit(30000, true).replace(TOKEN, "sut_bad")).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("STEP_UP_INVALID"));
        verify(hub, never()).approve(anyString(), anyString(), anyString(), anyString(), any());

        jdbc.sql("INSERT INTO pay_step_up_use (tenant_id, authorisation_ref, payment_id, used_at) VALUES ('bank-a', ?, 'approve:MND-9', now())")
                .param(REF).update();
        call("C-1001", "approve", "k-11", limit(30000, true)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("STEP_UP_INVALID"));
        verify(hub, never()).approve(anyString(), anyString(), anyString(), anyString(), any());
    }

    @Test
    void aCancelTheHubDoesNotAnswerShowsCancellingNotCancelledAndEmitsNothingUntilTheHubConfirms() throws Exception {
        when(hub.get("bank-a", "C-1001", "MND-1")).thenReturn(Optional.of(mandate("MND-1", "C-1001", Status.ACTIVE, 30000L)));
        when(hub.list("bank-a", "C-1001")).thenReturn(List.of(mandate("MND-1", "C-1001", Status.ACTIVE, 30000L)));
        when(hub.cancel(anyString(), anyString(), eq("C-1001"), eq("MND-1"))).thenThrow(new HubTimeout("no answer", null));
        String body = "{\"stepUpToken\":\"" + TOKEN + "\"}";
        call("C-1001", "cancel", "k-12", body).andExpect(status().isGatewayTimeout()).andExpect(jsonPath("$.code").value("HUB_TIMEOUT"));
        assertThat(events("payments.mandate.cancelled.v1")).isZero();
        mvc.perform(get("/api/v1/mandates").with(bffFor("C-1001"))).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.mandates[0].cancelling").value(true)).andExpect(jsonPath("$.mandates[0].status").value("ACTIVE"));

        // The same key again: iam answers the first use, the local record accepts the same subject, and the hub now confirms.
        when(hub.cancel(anyString(), anyString(), eq("C-1001"), eq("MND-1")))
                .thenReturn(new Changed(mandate("MND-1", "C-1001", Status.CANCELLED, 30000L)));
        call("C-1001", "cancel", "k-12", body).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.cancelling").value(false));
        assertThat(events("payments.mandate.cancelled.v1")).isEqualTo(1);
    }

    @Test
    void aHubStateConflictOnCancelIsA409AndTheCustomerIsNotLeftCancelling() throws Exception {
        when(hub.get("bank-a", "C-1001", "MND-1")).thenReturn(Optional.of(mandate("MND-1", "C-1001", Status.ACTIVE, 30000L)));
        when(hub.cancel(anyString(), anyString(), eq("C-1001"), eq("MND-1"))).thenReturn(new MandateHub.Refused("MANDATE_STATE_CONFLICT"));
        call("C-1001", "cancel", "k-13", "{\"stepUpToken\":\"" + TOKEN + "\"}").andExpect(status().isConflict());
        assertThat(jdbc.sql("SELECT count(*) FROM pay_mandate_cancelling").query(Integer.class).single()).isZero();
    }

    @Test
    void theHubsDebitAdviceIsStoredOnceShownUnderTheMandateAndAlertsTheCustomerOnce() throws Exception {
        MandateEventConsumer consumer = new MandateEventConsumer(notices, json);
        String advice = """
                {"id":"msg-1","type":"payment-hub.debit.advised.v1","tenantid":"bank-a","data":{"debitId":"DBT-1","mandateId":"MND-1",
                 "customerId":"C-1001","amount":{"currency":"SGD","amountMinor":12000},"outcome":"ACCEPTED","disputeClaim":true,
                 "advisedAt":"2026-12-16T09:05:00Z"}}""";
        assertThat(consumer.handle(advice)).isTrue();
        assertThat(consumer.handle(advice)).isFalse();
        assertThat(events("payments.mandate-debit.advised.v1")).isEqualTo(1);
        // The customer is alerted once: a stored alert and the event payment-process sends; it stays off the alert list (as the recall alert).
        assertThat(jdbc.sql("SELECT body FROM pay_alert WHERE kind = 'MANDATE_DEBIT' AND party_id = 'C-1001' AND source_key = 'DBT-1'")
                .query(String.class).list()).singleElement().asString().contains("S$120.00").contains("was taken");
        assertThat(events("payments.alert.raised.v1")).isEqualTo(1);
        mvc.perform(get("/api/v1/payment-alerts").with(bffFor("C-1001"))).andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        when(hub.get("bank-a", "C-1001", "MND-1")).thenReturn(Optional.of(mandate("MND-1", "C-1001", Status.ACTIVE, 30000L)));
        mvc.perform(get("/api/v1/mandates/MND-1").with(bffFor("C-1001"))).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.recentDebits[0].debitId").value("DBT-1")).andExpect(jsonPath("$.recentDebits[0].disputeClaim").value(true));
        mvc.perform(get("/api/v1/mandates/MND-1").with(bffFor("C-1002"))).andExpect(status().isNotFound());
    }

    @Test
    void aNewRequestIsAnAlertWithTheOrganisationAndTheLastDayToAnswer() throws Exception {
        MandateEventConsumer consumer = new MandateEventConsumer(notices, json);
        String asked = """
                {"id":"msg-9","type":"payment-hub.mandate.requested.v1","tenantid":"bank-a","data":{"mandateId":"MND-9","version":1,
                 "customerId":"C-1001","accountId":"100-200001-1","billerId":"SPS","billerName":"SP Services","requestedAt":"2026-12-16T09:10:00Z",
                 "requestExpiresAt":"2099-03-09T16:00:00Z"}}""";
        assertThat(consumer.handle(asked)).isTrue();
        assertThat(consumer.handle(asked)).isFalse();
        // The request ends at midnight in Singapore, so the day before is the last one.
        mvc.perform(get("/api/v1/payment-alerts").with(bffFor("C-1001"))).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.data[0].topic").value("MANDATE_REQUESTED"))
                .andExpect(jsonPath("$.data[0].title").value("New direct debit request"))
                .andExpect(jsonPath("$.data[0].body").value("SP Services asks to take payments from your account. The last day to answer is 9 Mar 2099. "
                        + "If you do not know them, decline it."));
        // A request that has ended already asks nothing of the customer.
        assertThat(consumer.handle(asked.replace("msg-9", "msg-10").replace("MND-9", "MND-10").replace("2099-", "2026-"))).isTrue();
        assertThat(events("payments.alert.raised.v1")).isEqualTo(1);
    }

    @Test
    void anEndByTheBillerIsAnAlertButTheCustomersOwnChangeIsNot() throws Exception {
        MandateEventConsumer consumer = new MandateEventConsumer(notices, json);
        String ended = """
                {"id":"msg-2","type":"payment-hub.mandate.changed.v1","tenantid":"bank-a","data":{"mandateId":"MND-1","version":3,
                 "customerId":"C-1001","accountId":"100-200001-1","status":"CANCELLED","change":"CANCELLED","changedBy":"BILLER",
                 "changedAt":"2026-12-16T09:10:00Z"}}""";
        assertThat(consumer.handle(ended)).isTrue();
        assertThat(consumer.handle(ended.replace("msg-2", "msg-3").replace("BILLER", "CUSTOMER"))).isTrue();
        assertThat(events("payments.mandate.ended.v1")).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM pay_alert WHERE kind = 'MANDATE_ENDED' AND party_id = 'C-1001'").query(Integer.class).single())
                .isEqualTo(1);
        assertThat(events("payments.alert.raised.v1")).isEqualTo(1);
    }

    @Test
    void theServiceScopeWithoutOnBehalfIsNotACustomerCall() throws Exception {
        RequestPostProcessor processOnly = jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payments.write"), new SimpleGrantedAuthority("SCOPE_svc:payments.read"));
        mvc.perform(get("/api/v1/mandates").with(processOnly).header("X-Customer-Id", "C-1001")).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/mandates/MND-1:cancel").with(processOnly).header("X-Customer-Id", "C-1001").header("Idempotency-Key", "k-x")
                .contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\"" + TOKEN + "\"}")).andExpect(status().isForbidden());
    }
}
