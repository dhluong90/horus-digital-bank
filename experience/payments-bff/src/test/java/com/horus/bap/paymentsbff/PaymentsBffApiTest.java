package com.horus.bap.paymentsbff;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.session.SessionStore;
import com.horus.bap.paymentsbff.adapter.in.kafka.PaymentEventListener;
import com.horus.bap.paymentsbff.application.port.in.PaymentUpdates;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Refused;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Started;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus.State;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** The payments channel API against the OpenAPI contract, and the live status push. payment-process, Redis and Kafka are faked. */
@SpringBootTest(properties = {"spring.kafka.listener.auto-startup=false"})
@AutoConfigureMockMvc
class PaymentsBffApiTest {

    static final String SPEC = "api/openapi.yaml";
    static final String E = "100-200001-1";
    static final String S = "100-200002-9";
    static final String PMT = "pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA";
    static final String BODY = "{\"type\":\"OWN_TRANSFER\",\"fromAccountId\":\"" + E + "\",\"toAccountId\":\"" + S
            + "\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":20000},\"reference\":\"Top up savings\"}";

    @Autowired MockMvc mvc;
    @Autowired PaymentUpdates updates;
    @Autowired PaymentEventListener listener;
    @MockitoBean PaymentProcess process;
    @MockitoBean SessionStore store;
    @MockitoBean JwtDecoder decoder;

    static RequestPostProcessor satish() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1001"))
                .authorities(new SimpleGrantedAuthority("SCOPE_payments:write"), new SimpleGrantedAuthority("SCOPE_payments:read"));
    }

    @Test
    void aTransferIsAcceptedWith202AndTheCallersKeyReachesTheProcess() throws Exception {
        when(process.start(any(), any(), eq("key-1"), any())).thenReturn(new Started(PMT, State.PENDING, false));
        mvc.perform(post("/v1/payments").with(satish()).header("Idempotency-Key", "key-1").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isAccepted()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(header().string("Location", "/v1/payments/" + PMT));
    }

    @Test
    void aSavedPayeeIdIsRelayedToTheProcessSoTheFirstPaymentStepUpCanApply() throws Exception {
        when(process.start(any(), any(), eq("key-p"), any())).thenReturn(new Started(PMT, State.PENDING, false));
        String body = "{\"type\":\"SG_FAST_ACCOUNT\",\"fromAccountId\":\"" + E + "\",\"payeeId\":\"pye_01JD0000000000000000000001\","
                + "\"creditorAccount\":{\"accountNumber\":\"0123456789\",\"bankCode\":\"DBSSSGSG\",\"name\":\"Lim Mei Ling\"},"
                + "\"amount\":{\"currency\":\"SGD\",\"amountMinor\":12000}}";
        mvc.perform(post("/v1/payments").with(satish()).header("Idempotency-Key", "key-p").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted()).andExpect(openApi().isValid(SPEC));
        var sent = org.mockito.ArgumentCaptor.forClass(PaymentProcess.Start.class);
        org.mockito.Mockito.verify(process).start(any(), any(), eq("key-p"), sent.capture());
        org.assertj.core.api.Assertions.assertThat(sent.getValue().payeeId()).isEqualTo("pye_01JD0000000000000000000001");
    }

    @Test
    void aChannelSentByTheAppIsIgnoredBecauseTheBffDerivesItFromTheSignInClient() throws Exception {
        when(process.start(any(), any(), eq("key-c"), any())).thenReturn(new Started(PMT, State.PENDING, false));
        mvc.perform(post("/v1/payments").with(satish()).header("Idempotency-Key", "key-c").contentType(MediaType.APPLICATION_JSON)
                        .content(BODY.replaceFirst("\\}$", ",\"channel\":\"WEB\"}")))
                .andExpect(status().isAccepted());
        // The command the port receives has no channel field to carry the app's value; RestPaymentProcess adds the derived one.
        org.assertj.core.api.Assertions.assertThat(PaymentProcess.Start.class.getRecordComponents())
                .extracting(java.lang.reflect.RecordComponent::getName).doesNotContain("channel");
    }

    @Test
    void aReplayIsAnswered202WithTheReplayHeader() throws Exception {
        when(process.start(any(), any(), eq("key-1"), any())).thenReturn(new Started(PMT, State.COMPLETED, true));
        mvc.perform(post("/v1/payments").with(satish()).header("Idempotency-Key", "key-1").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isAccepted()).andExpect(header().string("Idempotency-Replayed", "true")).andExpect(jsonPath("$.paymentId").value(PMT));
    }

    @Test
    void aSecondAccountThatIsTheFirstIsRefusedBeforeAnyCall() throws Exception {
        String same = BODY.replace(S, E);
        mvc.perform(post("/v1/payments").with(satish()).header("Idempotency-Key", "key-2").contentType(MediaType.APPLICATION_JSON).content(same))
                .andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("SAME_ACCOUNT"));
    }

    @Test
    void theProcessCodesPassThrough() throws Exception {
        when(process.start(any(), any(), eq("key-3"), any())).thenThrow(new Refused(422, "ACCOUNT_NOT_OWNED", "Not your account."));
        mvc.perform(post("/v1/payments").with(satish()).header("Idempotency-Key", "key-3").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("ACCOUNT_NOT_OWNED"));
    }

    @Test
    void aPaymentWaitingForConfirmationReadsPendingAuthAndKeepsThePollerWaiting() throws Exception {
        when(process.find(any(), any(), eq(PMT))).thenReturn(Optional.of(new PaymentStatus(PMT, State.PENDING_AUTH, "SG_FAST_ACCOUNT", E, S,
                Money.ofMinor("SGD", 100000), null, null, null, null, Instant.parse("2026-12-11T09:12:44Z"), null)));
        mvc.perform(get("/v1/payments/" + PMT).with(satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("PENDING_AUTH")).andExpect(header().string("Retry-After", "1"));
    }

    /** #301: S$3,000.00 asks for signing; the app gets the kind only, the amount and payee it signs are the status's own, and no reason. */
    @Test
    void aPaymentOfS3000WaitingForConfirmationAsksForSigningAndNeverSaysWhy() throws Exception {
        when(process.find(any(), any(), eq(PMT))).thenReturn(Optional.of(new PaymentStatus(PMT, State.PENDING_AUTH, "SG_FAST_ACCOUNT", E, S,
                Money.ofMinor("SGD", 300000), null, null, null, null, Instant.parse("2026-12-11T09:12:44Z"), null, PaymentStatus.SIGNING)));
        mvc.perform(get("/v1/payments/" + PMT).with(satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.authentication.kind").value("SIGNING")).andExpect(jsonPath("$.amount.amountMinor").value(300000))
                .andExpect(jsonPath("$.authentication.reasonCode").doesNotExist()).andExpect(jsonPath("$.reasonCode").doesNotExist());
    }

    @Test
    void aKindTheAppDoesNotKnowReadsAsStepUpAndAFinishedPaymentCarriesNone() {
        assertThat(PaymentStatus.authKindOf(State.PENDING_AUTH, "SOMETHING_NEW")).isEqualTo(PaymentStatus.STEP_UP);
        assertThat(PaymentStatus.authKindOf(State.PENDING_AUTH, "SIGNING")).isEqualTo(PaymentStatus.SIGNING);
        assertThat(PaymentStatus.authKindOf(State.COMPLETED, "SIGNING")).isNull();
        assertThat(PaymentStatus.authKindOf(State.PENDING_AUTH, null)).isNull();
    }

    @Test
    void aPendingPaymentAsksThePollerToWaitAndARejectedOneCarriesItsReason() throws Exception {
        when(process.find(any(), any(), eq(PMT))).thenReturn(Optional.of(new PaymentStatus(PMT, State.PENDING, "OWN_TRANSFER", E, S,
                Money.ofMinor("SGD", 20000), null, null, null, null, Instant.parse("2026-11-27T09:12:44Z"), null)));
        mvc.perform(get("/v1/payments/" + PMT).with(satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(header().string("Retry-After", "1"));
        String other = "pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFB";
        when(process.find(any(), any(), eq(other))).thenReturn(Optional.of(new PaymentStatus(other, State.REJECTED, "OWN_TRANSFER", E, S,
                Money.ofMinor("SGD", 350000), null, "LIMIT_EXCEEDED", "This payment would take today's total above your daily limit.",
                new PaymentStatus.LimitDetail(Money.ofMinor("SGD", 300000), Money.ofMinor("SGD", 120000), Money.ofMinor("SGD", 180000),
                        Instant.parse("2026-11-27T16:00:00Z")),
                Instant.parse("2026-11-27T09:14:02Z"), null)));
        mvc.perform(get("/v1/payments/" + other).with(satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.reasonCode").value("LIMIT_EXCEEDED")).andExpect(header().doesNotExist("Retry-After"))
                .andExpect(jsonPath("$.limit.daily.amountMinor").value(300000))
                .andExpect(jsonPath("$.limit.usedToday.amountMinor").value(120000))
                .andExpect(jsonPath("$.limit.remaining.currency").value("SGD"))
                .andExpect(jsonPath("$.limit.remaining.amountMinor").value(180000))
                .andExpect(jsonPath("$.limit.resetsAt").value("2026-11-27T16:00:00Z"))
                // an older payment-process sends neither figure: the fields are left out, not null
                .andExpect(jsonPath("$.limit.perPayment").doesNotExist()).andExpect(jsonPath("$.limit.sendable").doesNotExist());
    }

    /** #628: a refusal by the limit for one payment carries that limit and the most the customer can send now. */
    @Test
    void aRefusalByTheLimitForOnePaymentCarriesWhatCanBeSentNow() throws Exception {
        when(process.find(any(), any(), eq(PMT))).thenReturn(Optional.of(new PaymentStatus(PMT, State.REJECTED, "OWN_TRANSFER", E, S,
                Money.ofMinor("SGD", 21000), null, "PER_PAYMENT_LIMIT_EXCEEDED", "Send SGD 200.00 or less.",
                new PaymentStatus.LimitDetail(Money.ofMinor("SGD", 500000), Money.zero("SGD"), Money.ofMinor("SGD", 500000),
                        Instant.parse("2026-11-27T16:00:00Z"), Money.ofMinor("SGD", 20000), Money.ofMinor("SGD", 20000), false),
                Instant.parse("2026-11-27T09:14:02Z"), null)));
        mvc.perform(get("/v1/payments/" + PMT).with(satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.reasonCode").value("PER_PAYMENT_LIMIT_EXCEEDED"))
                .andExpect(jsonPath("$.limit.perPayment.amountMinor").value(20000))
                .andExpect(jsonPath("$.limit.sendable.amountMinor").value(20000))
                .andExpect(jsonPath("$.limit.daily.amountMinor").value(500000))
                .andExpect(jsonPath("$.limit.ownLimit").doesNotExist());
    }

    /** #695: a PayNow payee kind the payment type does not take keeps its own code and words, not the general text. */
    @Test
    void aPayeeKindTheTypeDoesNotTakeKeepsItsOwnWords() throws Exception {
        when(process.find(any(), any(), eq(PMT))).thenReturn(Optional.of(new PaymentStatus(PMT, State.REJECTED, "SG_FAMILY_ALLOWANCE", E, null,
                Money.ofMinor("SGD", 5000), null, "PROXY_KIND_NOT_ALLOWED", null, null, Instant.parse("2026-11-27T09:14:02Z"), null)));
        String body = mvc.perform(get("/v1/payments/" + PMT).with(satish())).andExpect(status().isOk())
                .andExpect(jsonPath("$.reasonCode").value("PROXY_KIND_NOT_ALLOWED")).andReturn().getResponse().getContentAsString();
        assertThat(body).contains("This kind of payment does not take that PayNow payee. Nothing was sent.")
                .doesNotContain("The payment could not be completed");
    }

    /** #628: the customer's own limit is named as such, so the app can offer to change it. */
    @Test
    void aRefusalByTheCustomersOwnLimitSaysSo() throws Exception {
        when(process.find(any(), any(), eq(PMT))).thenReturn(Optional.of(new PaymentStatus(PMT, State.REJECTED, "OWN_TRANSFER", E, S,
                Money.ofMinor("SGD", 4100), null, "LIMIT_EXCEEDED", null,
                new PaymentStatus.LimitDetail(Money.ofMinor("SGD", 3000), Money.zero("SGD"), Money.ofMinor("SGD", 3000),
                        Instant.parse("2026-11-27T16:00:00Z"), null, Money.ofMinor("SGD", 3000), true),
                Instant.parse("2026-11-27T09:14:02Z"), null)));
        mvc.perform(get("/v1/payments/" + PMT).with(satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.limit.ownLimit").value(true));
    }

    @Test
    void anUnknownPaymentIs404() throws Exception {
        when(process.find(any(), any(), eq(PMT))).thenReturn(Optional.empty());
        mvc.perform(get("/v1/payments/" + PMT).with(satish())).andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("PAYMENT_NOT_FOUND"));
    }

    @Test
    void noTokenIs401() throws Exception {
        mvc.perform(get("/v1/payments/" + PMT)).andExpect(status().isUnauthorized());
    }

    @Test
    void aFinishedPaymentIsPushedOnlyToItsOwnerAndACreatedEventIsNot() {
        List<PaymentStatus> satish = new ArrayList<>();
        List<PaymentStatus> bob = new ArrayList<>();
        List<PaymentStatus> otherTenant = new ArrayList<>();
        updates.subscribe("bank-a", "C-1001", satish::add);
        updates.subscribe("bank-a", "C-2002", bob::add);
        updates.subscribe("bank-b", "C-1001", otherTenant::add);
        listener.onEvent(event("CREATED", null));
        listener.onEvent(event("REJECTED", "LIMIT_EXCEEDED"));
        assertThat(satish).hasSize(1);
        assertThat(satish.get(0).status()).isEqualTo(State.REJECTED);
        assertThat(satish.get(0).reasonCode()).isEqualTo("LIMIT_EXCEEDED");
        assertThat(satish.get(0).amount()).isEqualTo(Money.ofMinor("SGD", 350000));
        assertThat(bob).isEmpty();
        assertThat(otherTenant).isEmpty();
    }

    @Test
    void aPaymentThatNowWaitsForConfirmationIsPushedToItsOwnerAsPendingAuth() {
        List<PaymentStatus> satish = new ArrayList<>();
        updates.subscribe("bank-a", "C-1001", satish::add);
        listener.onEvent("{\"specversion\":\"1.0\",\"type\":\"payments.order.pending-auth.v2\",\"tenantid\":\"bank-a\","
                + "\"time\":\"2026-12-11T09:14:02Z\",\"data\":{\"paymentId\":\"" + PMT + "\",\"status\":\"PENDING_AUTH\","
                + "\"paymentType\":\"SG_FAST_ACCOUNT\",\"partyId\":\"C-1001\",\"debtorAccountId\":\"" + E
                + "\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":100000}}}");
        assertThat(satish).hasSize(1);
        assertThat(satish.get(0).status()).isEqualTo(State.PENDING_AUTH);
        assertThat(satish.get(0).amount()).isEqualTo(Money.ofMinor("SGD", 100000));
    }

    static String event(String status, String reason) {
        return "{\"specversion\":\"1.0\",\"type\":\"payments.order." + status.toLowerCase() + ".v1\",\"tenantid\":\"bank-a\","
                + "\"time\":\"2026-11-27T09:14:02Z\",\"data\":{\"paymentId\":\"" + PMT + "\",\"status\":\"" + status
                + "\",\"paymentType\":\"INTERNAL_TRANSFER\",\"partyId\":\"C-1001\",\"debtorAccountId\":\"" + E + "\",\"creditorAccountId\":\"" + S
                + "\",\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":350000}"
                + (reason == null ? "" : ",\"reasonCode\":\"" + reason + "\",\"reasonMessage\":\"Over the limit.\"") + "}}";
    }
}
