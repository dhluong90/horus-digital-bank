package com.horus.bap.paymentsbff;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.session.SessionStore;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Refused;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Start;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Started;
import com.horus.bap.paymentsbff.application.port.out.ScheduledPaymentsGateway;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus.State;
import com.horus.bap.paymentsbff.domain.model.StandingInstruction;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * #311, #312: Satish Kumar (C-1001) pays his rent of S$500.00 to Tan Mei Ling on the 1st of each month, cancels a payment that waits for
 * its day, and skips one month. The customer is always the session's, the payee is shown as a label and a masked name, and what the app sends and
 * reads matches the contract.
 */
@SpringBootTest(properties = {"spring.kafka.listener.auto-startup=false"})
@AutoConfigureMockMvc
class ScheduledPaymentsBffApiTest {

    static final String SPEC = "api/openapi.yaml";
    static final String PMT = "pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA";
    static final String STI = "sti_01JZ9K3Q7M8T3V5R4N6P2B1CFA";
    static final String RENT = "{\"type\":\"SG_FAST_ACCOUNT\",\"fromAccountId\":\"100-200001-1\","
            + "\"creditorAccount\":{\"accountNumber\":\"0123456789\",\"bankCode\":\"DBSSSGSG\",\"name\":\"Tan Mei Ling\"},"
            + "\"amount\":{\"currency\":\"SGD\",\"amountMinor\":50000},\"reference\":\"Rent\",\"requestedExecutionDate\":\"2027-01-01\","
            + "\"recurrence\":{\"frequency\":\"MONTHLY\",\"interval\":1,\"count\":12}}";

    @Autowired MockMvc mvc;
    @MockitoBean PaymentProcess process;
    @MockitoBean ScheduledPaymentsGateway scheduled;
    @MockitoBean SessionStore store;
    @MockitoBean JwtDecoder decoder;

    static RequestPostProcessor satish() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1001"))
                .authorities(new SimpleGrantedAuthority("SCOPE_payments:write"), new SimpleGrantedAuthority("SCOPE_payments:read"));
    }

    static StandingInstruction rent(String status) {
        return rent(status, null);
    }

    static StandingInstruction rent(String status, Integer cancelledOccurrence) {
        return new StandingInstruction(STI, status, "SG_FAST_ACCOUNT", "100-200001-1", Money.ofMinor("SGD", 50_000),
                StandingInstruction.labelOf("ACCOUNT", "0123456789", null), "Tan M*** L***", "Rent",
                "MONTHLY", 1, 12, null, 2, LocalDate.parse("2027-02-01"), cancelledOccurrence);
    }

    @Test
    void theDateAndTheRepeatReachTheProcessAndNothingElseDoes() throws Exception {
        when(process.start(any(), any(), any(), any())).thenReturn(new Started(PMT, State.PENDING, false));
        mvc.perform(post("/v1/payments").with(satish()).header("Idempotency-Key", "k-rent").contentType(MediaType.APPLICATION_JSON).content(RENT))
                .andExpect(status().isAccepted()).andExpect(openApi().isValid(SPEC));

        ArgumentCaptor<Start> sent = ArgumentCaptor.forClass(Start.class);
        verify(process).start(any(), any(), any(), sent.capture());
        assertThat(sent.getValue().requestedExecutionDate()).isEqualTo(LocalDate.parse("2027-01-01"));
        assertThat(sent.getValue().recurrence().frequency()).isEqualTo("MONTHLY");
        assertThat(sent.getValue().recurrence().count()).isEqualTo(12);
    }

    @Test
    void aRepeatWithNoFirstDateOrWithBothACountAndAnEndDateIsRefusedBeforeAnythingIsSent() throws Exception {
        mvc.perform(post("/v1/payments").with(satish()).header("Idempotency-Key", "k-nodate").contentType(MediaType.APPLICATION_JSON)
                        .content(RENT.replace("\"requestedExecutionDate\":\"2027-01-01\",", "")))
                .andExpect(status().isUnprocessableContent());
        mvc.perform(post("/v1/payments").with(satish()).header("Idempotency-Key", "k-both").contentType(MediaType.APPLICATION_JSON)
                        .content(RENT.replace("\"count\":12", "\"count\":12,\"endDate\":\"2027-12-01\"")))
                .andExpect(status().isUnprocessableContent());
        verifyNoInteractions(process);
    }

    @Test
    void cancellingUsesTheSessionsCustomerWhateverTheBodySays() throws Exception {
        mvc.perform(post("/v1/payments/" + PMT + ":cancel").with(satish()).header("Idempotency-Key", "k-cancel")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"partyId\":\"C-9999\",\"tenantId\":\"bank-z\"}"))
                .andExpect(status().isNoContent());
        verify(scheduled).cancel("bank-a", "C-1001", "k-cancel", PMT);
    }

    @Test
    void anotherCustomersPaymentLooksLikeNoPayment() throws Exception {
        org.mockito.Mockito.doThrow(new Refused(404, "PAYMENT_NOT_FOUND", "There is no such payment for you."))
                .when(scheduled).cancel("bank-a", "C-1001", "k-other", PMT);
        mvc.perform(post("/v1/payments/" + PMT + ":cancel").with(satish()).header("Idempotency-Key", "k-other"))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("PAYMENT_NOT_FOUND"));
    }

    @Test
    void thePlanShowsThePayeeMaskedAndSkipReturnsThePlan() throws Exception {
        when(scheduled.list("bank-a", "C-1001")).thenReturn(List.of(rent("ACTIVE")));
        mvc.perform(get("/v1/payments/standing-instructions").with(satish()))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data[0].payeeLabel").value(StandingInstruction.labelOf("ACCOUNT", "0123456789", null)))
                .andExpect(jsonPath("$.data[0].payeeName").value("Tan M*** L***"))
                .andExpect(jsonPath("$.data[0].nextRun").value("2027-02-01"))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("0123456789"))));

        when(scheduled.skip("bank-a", "C-1001", "k-skip", STI, null)).thenReturn(rent("ACTIVE"));
        // An app that sends no body yet still skips the next payment (the validator of the contract wants a content type, so it is not used here).
        mvc.perform(post("/v1/payments/standing-instructions/" + STI + ":skip").with(satish()).header("Idempotency-Key", "k-skip"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.instructionId").value(STI))
                .andExpect(jsonPath("$.cancelledOccurrence").doesNotExist());
    }

    /** #740: the app says which payment it showed as next, and learns whether that one was cancelled. */
    @Test
    void aSkipNamesThePaymentTheCustomerSawAndTheAnswerSaysWhetherItWasCancelled() throws Exception {
        when(scheduled.skip("bank-a", "C-1001", "k-skip-1", STI, 1)).thenReturn(rent("ACTIVE", 1));
        mvc.perform(post("/v1/payments/standing-instructions/" + STI + ":skip").with(satish()).header("Idempotency-Key", "k-skip-1")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"occurrence\":1}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.cancelledOccurrence").value(1));
        mvc.perform(post("/v1/payments/standing-instructions/" + STI + ":skip").with(satish()).header("Idempotency-Key", "k-skip-0")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"occurrence\":0}")).andExpect(status().isUnprocessableContent());
    }

    @Test
    void theScheduledListIsTheSessionCustomersAndPassedOnWithItsRunDay() throws Exception {
        when(scheduled.scheduledOneOffs("bank-a", "C-1001", null, 20)).thenReturn(new tools.jackson.databind.ObjectMapper().readTree(
                "{\"data\":[{\"paymentId\":\"" + PMT + "\",\"paymentType\":\"SG_FAST_ACCOUNT\",\"status\":\"SCHEDULED\","
                        + "\"amount\":{\"currency\":\"SGD\",\"amountMinor\":50000},\"payeeName\":\"T*** M***\",\"runsOn\":\"2027-01-04\","
                        + "\"createdAt\":\"2026-12-20T01:00:00Z\"}],\"hasNext\":false}"));
        mvc.perform(get("/v1/payments/scheduled").param("limit", "20").with(satish())).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.data[0].runsOn").value("2027-01-04"));
        mvc.perform(get("/v1/payments/scheduled").param("limit", "500").with(satish())).andExpect(status().isUnprocessableContent());
    }

    @Test
    void changingTheAmountSendsTheSessionCustomerAndTheToken() throws Exception {
        when(scheduled.changeAmount("bank-a", "C-1001", "k-amt", STI, Money.ofMinor("SGD", 60_000), "stp-1")).thenReturn(rent("ACTIVE"));
        mvc.perform(post("/v1/payments/standing-instructions/" + STI + ":change-amount")
                        .with(satish()).header("Idempotency-Key", "k-amt").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":{\"currency\":\"SGD\",\"amountMinor\":60000},\"stepUpToken\":\"stp-1\"}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.instructionId").value(STI));
    }

    @Test
    void aRaiseWithoutAStepUpTokenIsTheRefusalPaymentsGives() throws Exception {
        when(scheduled.changeAmount("bank-a", "C-1001", "k-raise", STI, Money.ofMinor("SGD", 200_000), null))
                .thenThrow(new Refused(422, "STEP_UP_REQUIRED", "Please confirm this change."));
        mvc.perform(post("/v1/payments/standing-instructions/" + STI + ":change-amount").with(satish()).header("Idempotency-Key", "k-raise")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":{\"currency\":\"SGD\",\"amountMinor\":200000}}"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("STEP_UP_REQUIRED"));
    }

    @Test
    void theRunDayOfAWaitingPaymentIsShownOnlyWhenPaymentsSaysItIsTheirs() throws Exception {
        PaymentStatus waiting = new PaymentStatus(PMT, State.PENDING, "SG_FAST_ACCOUNT", "100-200001-1", "0123456789", Money.ofMinor("SGD", 50_000),
                "Rent", null, null, null, java.time.Instant.parse("2026-12-20T01:00:00Z"), null, null, null, null, null,
                LocalDate.parse("2027-01-02"));
        when(process.find("bank-a", "C-1001", PMT)).thenReturn(java.util.Optional.of(waiting));
        when(scheduled.runsOn("bank-a", "C-1001", PMT)).thenReturn(java.util.Optional.of(LocalDate.parse("2027-01-04")));
        mvc.perform(get("/v1/payments/" + PMT).with(satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.scheduledFor").value("2027-01-02")).andExpect(jsonPath("$.runsOn").value("2027-01-04"));
        when(scheduled.runsOn("bank-a", "C-1001", PMT)).thenReturn(java.util.Optional.empty());
        mvc.perform(get("/v1/payments/" + PMT).with(satish())).andExpect(status().isOk()).andExpect(jsonPath("$.runsOn").doesNotExist());
    }
}
