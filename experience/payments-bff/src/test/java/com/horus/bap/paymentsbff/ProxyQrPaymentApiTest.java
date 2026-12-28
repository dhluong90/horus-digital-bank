package com.horus.bap.paymentsbff;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.session.SessionStore;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Refused;
import com.horus.bap.paymentsbff.domain.model.RefusalWording;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Started;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Unavailable;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus.State;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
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
 * #437: Satish pays a PayNow mobile number after a name check, and pays a scanned SGQR of Rohan's shop. The lookup and the QR payload
 * reach payment-process; the payload is never logged.
 */
@SpringBootTest(properties = {"spring.kafka.listener.auto-startup=false"})
@AutoConfigureMockMvc
class ProxyQrPaymentApiTest {

    static final String SPEC = "api/openapi.yaml";
    static final String PMT = "pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA";
    static final String LOOKUP = "pxl_01JZ9K3Q7M8T3V5R4N6P2B1CFB";
    static final String EVERYDAY = "100-200001-1";
    /** An SGQR payload with a merchant name and a UEN: personal data the BFF must never write to a log. */
    static final String QR = "00020101021226370009SG.PAYNOW010120213201912345K03011520420271231520400005303702540512.505802SG5909ROHAN SHOP6009Singapore62070103A1B63041D2F";

    @Autowired MockMvc mvc;
    @MockitoBean PaymentProcess process;
    @MockitoBean SessionStore store;
    @MockitoBean JwtDecoder decoder;

    private ListAppender<ILoggingEvent> logs;
    private Logger root;

    @BeforeEach
    void captureLogs() {
        root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        root.setLevel(Level.TRACE);
        logs = new ListAppender<>();
        logs.start();
        root.addAppender(logs);
    }

    @AfterEach
    void stopCapture() {
        root.detachAppender(logs);
    }

    static RequestPostProcessor satish() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1001"))
                .authorities(new SimpleGrantedAuthority("SCOPE_payments:write"), new SimpleGrantedAuthority("SCOPE_payments:read"));
    }

    private static String proxyBody() {
        return "{\"type\":\"PAYNOW_PROXY\",\"fromAccountId\":\"" + EVERYDAY + "\",\"lookupId\":\"" + LOOKUP
                + "\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":2500},\"reference\":\"Lunch\"}";
    }

    private static String qrBody(long minor, String reference) {
        return "{\"type\":\"SGQR\",\"fromAccountId\":\"" + EVERYDAY + "\",\"lookupId\":\"" + LOOKUP + "\",\"qrPayload\":\"" + QR
                + "\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":" + minor + "},\"reference\":\"" + reference + "\"}";
    }

    private org.springframework.test.web.servlet.ResultActions send(String key, String body) throws Exception {
        return mvc.perform(post("/v1/payments").with(satish()).header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void satishPaysAPayNowProxyWithTheLookupOfHisNameCheck() throws Exception {
        when(process.start(any(), any(), eq("k-proxy"), any())).thenReturn(new Started(PMT, State.PENDING, false));
        send("k-proxy", proxyBody()).andExpect(status().isAccepted()).andExpect(openApi().isValid(SPEC));
        ArgumentCaptor<PaymentProcess.Start> sent = ArgumentCaptor.forClass(PaymentProcess.Start.class);
        verify(process).start(eq("bank-a"), eq("C-1001"), eq("k-proxy"), sent.capture());
        assertThat(sent.getValue().type()).isEqualTo("PAYNOW_PROXY");
        assertThat(sent.getValue().proxyLookupId()).isEqualTo(LOOKUP);
        assertThat(sent.getValue().qrPayload()).isNull();
        assertThat(sent.getValue().creditor()).isNull();
        assertThat(sent.getValue().toAccountId()).isNull();
    }

    /** #762: the saved payee tells the services whether the customer already confirmed a payment to it. A scanned code never names one. */
    @Test
    void aSavedPayNowPayeeReachesTheProcessAndAQrMayNotNameOne() throws Exception {
        when(process.start(any(), any(), any(), any())).thenReturn(new Started(PMT, State.PENDING, false));
        String saved = "\"payeeId\":\"pye_01JD0000000000000000000009\",\"amount\"";
        for (String type : List.of("PAYNOW_PROXY", "FAMILY_ALLOWANCE")) {
            send("k-saved-" + type, proxyBody().replace("PAYNOW_PROXY", type).replace("\"amount\"", saved)).andExpect(status().isAccepted())
                    .andExpect(openApi().isValid(SPEC));
        }
        ArgumentCaptor<PaymentProcess.Start> sent = ArgumentCaptor.forClass(PaymentProcess.Start.class);
        verify(process, org.mockito.Mockito.times(2)).start(any(), any(), any(), sent.capture());
        assertThat(sent.getAllValues()).extracting(PaymentProcess.Start::payeeId).containsOnly("pye_01JD0000000000000000000009");
        send("k-qr-saved", qrBody(1250, "INV-7").replace("\"amount\"", saved)).andExpect(status().isUnprocessableEntity());
        org.mockito.Mockito.verifyNoMoreInteractions(process);
    }

    /** #340: FAMILY_ALLOWANCE is a line of configuration (channel-types and proxy-types), not code; it is paid like a PayNow proxy. */
    @Test
    void satishPaysAFamilyAllowanceTypeThatIsOnlyConfiguredAndNoAccountOrQrIsAccepted() throws Exception {
        when(process.start(any(), any(), eq("k-fa"), any())).thenReturn(new Started(PMT, State.PENDING, false));
        send("k-fa", proxyBody().replace("PAYNOW_PROXY", "FAMILY_ALLOWANCE")).andExpect(status().isAccepted()).andExpect(openApi().isValid(SPEC));
        ArgumentCaptor<PaymentProcess.Start> sent = ArgumentCaptor.forClass(PaymentProcess.Start.class);
        verify(process).start(eq("bank-a"), eq("C-1001"), eq("k-fa"), sent.capture());
        assertThat(sent.getValue().type()).isEqualTo("FAMILY_ALLOWANCE");
        assertThat(sent.getValue().proxyLookupId()).isEqualTo(LOOKUP);
        assertThat(sent.getValue().creditor()).isNull();
        // a QR payload or an account is not part of this type; a missing lookup is refused before any call
        send("k-fa-qr", proxyBody().replace("PAYNOW_PROXY", "FAMILY_ALLOWANCE").replace("\"reference\"", "\"qrPayload\":\"" + QR + "\",\"reference\""))
                .andExpect(status().isUnprocessableEntity());
        send("k-fa-nolookup", proxyBody().replace("PAYNOW_PROXY", "FAMILY_ALLOWANCE").replace("\"lookupId\":\"" + LOOKUP + "\",", ""))
                .andExpect(status().isUnprocessableEntity());
    }

    /** #340, Kien: a type the bank has not configured is refused at the edge with the contract's code, with or without toAccountId. */
    @Test
    void anUnknownTypeIsRefusedAtTheEdgeWithOrWithoutAnAccountAndNeverReachesTheProcess() throws Exception {
        String bare = proxyBody().replace("PAYNOW_PROXY", "GOLD_ALLOWANCE");
        send("k-unk1", bare).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("PAYMENT_TYPE_UNSUPPORTED"));
        send("k-unk2", bare.replace("\"lookupId\":\"" + LOOKUP + "\",", "")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("PAYMENT_TYPE_UNSUPPORTED"));
        send("k-unk3", bare.replace("\"lookupId\":\"" + LOOKUP + "\",", "\"toAccountId\":\"200-300002-2\","))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("PAYMENT_TYPE_UNSUPPORTED"));
        org.mockito.Mockito.verifyNoInteractions(process);
    }

    /** #340, Kien: a type that is configured but switched off by the bank answers PAYMENT_TYPE_UNSUPPORTED (payment-process says INACTIVE). */
    @Test
    void aConfiguredTypeThatIsSwitchedOffIsRefusedAsUnsupported() throws Exception {
        when(process.start(any(), any(), eq("k-off"), any())).thenThrow(new Refused(422, "PAYMENT_TYPE_UNSUPPORTED", "This payment type is not supported."));
        send("k-off", proxyBody().replace("PAYNOW_PROXY", "FAMILY_ALLOWANCE")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("PAYMENT_TYPE_UNSUPPORTED"));
    }

    @Test
    void satishPaysAScannedQrAndBothTheLookupAndThePayloadReachTheProcess() throws Exception {
        when(process.start(any(), any(), eq("k-qr"), any())).thenReturn(new Started(PMT, State.PENDING, false));
        send("k-qr", qrBody(1250, "INV-7")).andExpect(status().isAccepted()).andExpect(openApi().isValid(SPEC));
        ArgumentCaptor<PaymentProcess.Start> sent = ArgumentCaptor.forClass(PaymentProcess.Start.class);
        verify(process).start(any(), any(), eq("k-qr"), sent.capture());
        assertThat(sent.getValue().type()).isEqualTo("SGQR");
        assertThat(sent.getValue().proxyLookupId()).isEqualTo(LOOKUP);
        assertThat(sent.getValue().qrPayload()).isEqualTo(QR);
        assertThat(sent.getValue().amount()).isEqualTo(Money.ofMinor("SGD", 1250));
    }

    @Test
    void theQrPayloadIsNeverLoggedNorEchoedOnSuccessRefusalOrOutage() throws Exception {
        when(process.start(any(), any(), eq("k-ok"), any())).thenReturn(new Started(PMT, State.PENDING, false));
        when(process.start(any(), any(), eq("k-refused"), any())).thenThrow(new Refused(422, "QR_AMOUNT_MISMATCH", "payload " + QR));
        when(process.start(any(), any(), eq("k-down"), any())).thenThrow(new Unavailable("payment-process unreachable", new RuntimeException("body " + QR)));
        String echoed = send("k-ok", qrBody(1250, "INV-7")).andReturn().getResponse().getContentAsString();
        echoed += send("k-refused", qrBody(1250, "INV-7")).andExpect(status().isUnprocessableEntity()).andReturn().getResponse().getContentAsString();
        echoed += send("k-down", qrBody(1250, "INV-7")).andReturn().getResponse().getContentAsString();
        send("k-bad", qrBody(1250, "INV-7").replace("\"lookupId\":\"" + LOOKUP + "\",", "")).andExpect(status().isUnprocessableEntity());

        assertThat(echoed).doesNotContain(QR).doesNotContain("ROHAN SHOP");
        assertThat(logs.list).isNotEmpty();
        for (ILoggingEvent e : logs.list) {
            assertThat(e.getFormattedMessage()).doesNotContain(QR).doesNotContain("ROHAN SHOP");
            assertThat(String.valueOf(e.getThrowableProxy() == null ? "" : ch.qos.logback.classic.spi.ThrowableProxyUtil.asString(e.getThrowableProxy())))
                    .doesNotContain(QR);
        }
    }

    @Test
    void aCreatePaymentRefusalNeverCarriesTheUpstreamDetailOrAnUnlistedCode() throws Exception {
        when(process.start(any(), any(), eq("k-restricted"), any()))
                .thenThrow(new Refused(422, "ACCOUNT_RESTRICTED", "Creditor ROHAN SHOP is under control C-17"));
        when(process.start(any(), any(), eq("k-aml"), any())).thenThrow(new Refused(422, "aml_hit", "AML watchlist match"));
        when(process.start(any(), any(), eq("k-limit"), any())).thenThrow(new Refused(422, "LIMIT_EXCEEDED", "upstream limit text 3000"));
        send("k-restricted", qrBody(1250, "INV-7")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("PAYMENT_DECLINED"))
                .andExpect(jsonPath("$.detail").value(RefusalWording.GENERIC))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("ROHAN"))))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("ACCOUNT_RESTRICTED"))));
        send("k-aml", qrBody(1250, "INV-7")).andExpect(jsonPath("$.code").value("PAYMENT_DECLINED"))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("AML"))));
        send("k-limit", qrBody(1250, "INV-7")).andExpect(jsonPath("$.code").value("LIMIT_EXCEEDED"))
                .andExpect(jsonPath("$.detail").value(RefusalWording.forCustomer("LIMIT_EXCEEDED")));
    }

    @Test
    void aPaymentRefusedBecauseTheMoneyIsLockedKeepsFundsLockedAndFixedWording() throws Exception {
        when(process.start(any(), any(), eq("k-locked"), any())).thenThrow(new Refused(422, "FUNDS_LOCKED", "lien LIN-1 holds 10000.00"));
        send("k-locked", qrBody(1250, "INV-7")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("FUNDS_LOCKED"))
                .andExpect(jsonPath("$.detail").value(RefusalWording.forCustomer("FUNDS_LOCKED")))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("LIN-1"))));
    }

    @Test
    void aQrPaymentNeedsItsLookupAndItsPayloadAndAProxyPaymentTakesNoPayload() throws Exception {
        send("k-1", qrBody(1250, "INV-7").replace("\"qrPayload\":\"" + QR + "\",", ""))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED")).andExpect(openApi().isValid(SPEC));
        send("k-2", proxyBody().replace("\"lookupId\"", "\"qrPayload\":\"" + QR + "\",\"lookupId\"")).andExpect(status().isUnprocessableEntity());
        send("k-3", proxyBody().replace("\"lookupId\":\"" + LOOKUP + "\",", "")).andExpect(status().isUnprocessableEntity());
        send("k-4", proxyBody().replace("\"type\":\"PAYNOW_PROXY\"", "\"type\":\"OWN_TRANSFER\",\"toAccountId\":\"100-200002-9\""))
                .andExpect(status().isUnprocessableEntity());
        verifyNoInteractions(process);
    }

    @Test
    void aQrThatFixedAnotherAmountEndsRejectedWithFixedWordingAndNoPayloadEcho() throws Exception {
        when(process.find("bank-a", "C-1001", PMT)).thenReturn(Optional.of(new PaymentStatus(PMT, State.REJECTED, "PAYNOW_PROXY", EVERYDAY, null,
                Money.ofMinor("SGD", 1000), "INV-7", "QR_AMOUNT_MISMATCH", "payments said: " + QR, null, Instant.parse("2026-12-12T09:00:00Z"),
                Instant.parse("2026-12-12T09:00:01Z"))));
        String body = mvc.perform(get("/v1/payments/" + PMT).with(satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.reasonCode").value("QR_AMOUNT_MISMATCH"))
                .andExpect(jsonPath("$.reasonMessage").value("This QR fixes the amount. Pay the amount shown.")).andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain(QR);
    }

    /** The hub refused Tan Wei Ming's SGD 10.00 because the name did not match (#442): fixed wording, no upstream text. */
    @Test
    void aHubNameRefusalEndsRejectedAsNameMismatchWithFixedWording() throws Exception {
        when(process.find("bank-a", "C-1001", PMT)).thenReturn(Optional.of(new PaymentStatus(PMT, State.REJECTED, "PAYNOW_PROXY", EVERYDAY, null,
                Money.ofMinor("SGD", 1000), "INV-8", "NAME_MISMATCH", "hub said: Rohan Nair", null, Instant.parse("2026-12-12T09:00:00Z"),
                Instant.parse("2026-12-12T09:00:01Z"))));
        String body = mvc.perform(get("/v1/payments/" + PMT).with(satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.reasonCode").value("NAME_MISMATCH"))
                .andExpect(jsonPath("$.reasonMessage").value("The name does not match the account. No money moved. Check the name and try again."))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("Rohan Nair");
    }
}
