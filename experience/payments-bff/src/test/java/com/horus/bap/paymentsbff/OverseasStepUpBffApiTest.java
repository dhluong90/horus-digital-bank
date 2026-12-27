package com.horus.bap.paymentsbff;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.session.SessionStore;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway.Challenge;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway.Issued;
import com.horus.bap.paymentsbff.domain.model.OverseasView;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Signing a payment abroad (M6, #338). The step-up is bound to the keyed reference payment-process stores (ADR-0014); the BFF relays it to iam
 * and nowhere else: not to the app, not to a log, not in an error. What the customer confirmed is the view of one read, named by its caseVersion.
 */
@SpringBootTest(properties = {"spring.kafka.listener.auto-startup=false"})
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class OverseasStepUpBffApiTest {

    static final String SPEC = "api/openapi.yaml";
    static final String PMT = "pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA";
    static final String FROM = "acc_01JZ0000000000000000000001";
    static final String DIGEST = "OVERSEAS1:k1:e681809b5b67e9b1099bb34e8565210c9fab36a5fa3b04c252770139fbc1818b";
    static final Money DEBIT = Money.ofMinor("SGD", 134250);
    static final OverseasView VIEW = new OverseasView("US", "CHASUS33", "A*** K***", "***9012", "fxq_1", Money.ofMinor("USD", 100000));
    static final String VERSION = VIEW.caseVersion(PMT, "SG_SWIFT_OUT", DEBIT);
    static final PaymentStatus ORDER = new PaymentStatus(PMT, PaymentStatus.State.PENDING_AUTH, "SG_SWIFT_OUT", FROM, null, DEBIT, null, null, null,
            null, Instant.parse("2026-12-10T09:00:00Z"), null);
    static final PaymentProcess.StoredCreditor STORED = new PaymentProcess.StoredCreditor(null, null, null, DIGEST, VIEW);

    @Autowired MockMvc mvc;
    @MockitoBean StepUpGateway iam;
    @MockitoBean PaymentProcess process;
    @MockitoBean SessionStore store;
    @MockitoBean JwtDecoder decoder;

    private org.springframework.test.web.servlet.ResultActions signing(String binding, String key) throws Exception {
        return mvc.perform(post("/v1/payments/step-ups").with(StepUpBffApiTest.satish()).header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content("{\"action\":\"PAYMENT_ORDER_SIGN\",\"binding\":" + binding + "}"));
    }

    @Test
    void satishSignsTheViewHeConfirmedAndIamGetsTheKeyedReferenceAndAMaskedDisplayOnly(CapturedOutput log) throws Exception {
        when(process.find("bank-a", "C-1001", PMT)).thenReturn(Optional.of(ORDER));
        when(process.findCreditor("bank-a", "C-1001", PMT)).thenReturn(Optional.of(STORED));
        when(iam.challenge(any(), any(), any(), any(), any(), any(), any())).thenReturn(new Issued(new Challenge(StepUpBffApiTest.SUP,
                "PAYMENT_ORDER_SIGN", "SMS_OTP", "PENDING", Instant.parse("2026-12-10T09:03:00Z"), 5, Map.of()), false));
        // The app also tries to name its own creditorRef and amount; both are ignored.
        String response = signing("{\"paymentId\":\"" + PMT + "\",\"caseVersion\":\"" + VERSION + "\",\"creditorRef\":\"OCBCSGSG:999"
                + "\",\"amountMinor\":\"1\"}", "k-ok").andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andReturn().getResponse().getContentAsString();
        Map<String, String> facts = Map.of("paymentId", PMT, "debtorAccountId", FROM, "creditorRef", DIGEST, "currency", "SGD", "amountMinor", "134250");
        var display = ArgumentCaptor.forClass(StepUpGateway.Display.class);
        verify(iam).challenge(eq("bank-a"), eq("C-1001"), eq("k-ok"), eq("PAYMENT_ORDER_SIGN"), eq(null), eq(facts), display.capture());
        assertThat(display.getValue()).isEqualTo(new StepUpGateway.Display("SGD", 134250L, "A*** K*** ***9012, US"));
        assertThat(display.getValue().toString()).doesNotContain("k1:").doesNotContain("e681809b");
        // F5: the digest is never returned, nor logged.
        assertThat(response).doesNotContain("e681809b").doesNotContain("OVERSEAS1");
        assertThat(log.getAll()).doesNotContain("e681809b").doesNotContain("OVERSEAS1:k1");
    }

    @Test
    void ifTheViewMovedSinceTheCustomerConfirmedItTheAnswerIs409AndIamIsNotCalled(CapturedOutput log) throws Exception {
        when(process.find("bank-a", "C-1001", PMT)).thenReturn(Optional.of(ORDER));
        var moved = new OverseasView("US", "CHASUS33", "A*** K***", "***9999", "fxq_1", Money.ofMinor("USD", 100000));
        when(process.findCreditor("bank-a", "C-1001", PMT)).thenReturn(Optional.of(new PaymentProcess.StoredCreditor(null, null, null, DIGEST, moved)));
        String body = signing("{\"paymentId\":\"" + PMT + "\",\"caseVersion\":\"" + VERSION + "\"}", "k-409").andExpect(status().isConflict())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("CASE_CHANGED")).andReturn().getResponse().getContentAsString();
        verifyNoInteractions(iam);
        // The correlation id is a random ULID; it may hold 9999 by chance, so it is left out of the scan.
        assertThat(body.replaceAll("[0-9A-HJKMNP-TV-Z]{26}", "<ulid>")).doesNotContain("e681809b").doesNotContain("9999");
        assertThat(log.getAll()).doesNotContain("e681809b");
    }

    @Test
    void aPaymentAbroadThatCarriesAnAccountIdIsStillBoundByTheCaseVersion() throws Exception {
        var withAccount = new PaymentStatus(PMT, PaymentStatus.State.PENDING_AUTH, "SG_SWIFT_OUT", FROM, "acc_01JZ0000000000000000000002", DEBIT, null, null, null,
                null, Instant.parse("2026-12-10T09:00:00Z"), null);
        when(process.find("bank-a", "C-1001", PMT)).thenReturn(Optional.of(withAccount));
        when(process.findCreditor("bank-a", "C-1001", PMT)).thenReturn(Optional.of(STORED));
        signing("{\"paymentId\":\"" + PMT + "\"}", "k-acct").andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        verifyNoInteractions(iam);
    }

    @Test
    void aSignWithoutTheVersionOfTheViewIsRefusedAndIamIsNotCalled() throws Exception {
        when(process.find("bank-a", "C-1001", PMT)).thenReturn(Optional.of(ORDER));
        when(process.findCreditor("bank-a", "C-1001", PMT)).thenReturn(Optional.of(STORED));
        signing("{\"paymentId\":\"" + PMT + "\"}", "k-nov").andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        verifyNoInteractions(iam);
    }

    @Test
    void anAnswerWithoutTheKeyedReferenceIs503AndThereIsNoFallBackToAnAccount() throws Exception {
        when(process.find("bank-a", "C-1001", PMT)).thenReturn(Optional.of(ORDER));
        when(process.findCreditor("bank-a", "C-1001", PMT)).thenReturn(Optional.of(new PaymentProcess.StoredCreditor("123456789012", "CHASUS33", null, null, VIEW)));
        signing("{\"paymentId\":\"" + PMT + "\",\"caseVersion\":\"" + VERSION + "\"}", "k-503").andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"));
        verifyNoInteractions(iam);
    }

    @Test
    void anotherCustomersPaymentIs404AndNoCreditorIsRead() throws Exception {
        when(process.find("bank-a", "C-1001", PMT)).thenReturn(Optional.empty());
        signing("{\"paymentId\":\"" + PMT + "\",\"caseVersion\":\"" + VERSION + "\"}", "k-404").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PAYMENT_NOT_FOUND"));
        org.mockito.Mockito.verify(process, org.mockito.Mockito.never()).findCreditor(any(), any(), any());
        verifyNoInteractions(iam);
    }

    @Test
    void aFinishedPaymentIs409NotPendingAndNoCreditorIsRead() throws Exception {
        when(process.find("bank-a", "C-1001", PMT)).thenReturn(Optional.of(new PaymentStatus(PMT, PaymentStatus.State.COMPLETED, "SG_SWIFT_OUT", FROM, null,
                DEBIT, null, null, null, null, Instant.parse("2026-12-10T09:00:00Z"), Instant.parse("2026-12-10T09:01:00Z"))));
        signing("{\"paymentId\":\"" + PMT + "\",\"caseVersion\":\"" + VERSION + "\"}", "k-done").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_NOT_PENDING"));
        org.mockito.Mockito.verify(process, org.mockito.Mockito.never()).findCreditor(any(), any(), any());
    }

    @Test
    void theStoredCreditorNeverPrintsItsReference() {
        assertThat(STORED.toString()).doesNotContain("e681809b").doesNotContain("OVERSEAS1");
    }
}
