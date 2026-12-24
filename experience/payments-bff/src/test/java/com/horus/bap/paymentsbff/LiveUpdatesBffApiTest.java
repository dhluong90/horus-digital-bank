package com.horus.bap.paymentsbff;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.session.SessionStore;
import com.horus.bap.paymentsbff.adapter.in.kafka.PaymentEventListener;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Unavailable;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus.State;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * What reaches an open customer stream (#659, #661): the frames as the app receives them, from the events as payments publishes them on
 * {@code payments.events.v1}.
 */
@SpringBootTest(properties = {"spring.kafka.listener.auto-startup=false"})
@AutoConfigureMockMvc
class LiveUpdatesBffApiTest {

    @Autowired MockMvc mvc;
    @Autowired PaymentEventListener listener;
    @MockitoBean PaymentProcess process;
    @MockitoBean SessionStore store;
    @MockitoBean JwtDecoder decoder;

    private MockHttpServletResponse openStream() throws Exception {
        return mvc.perform(get("/v1/payments/stream").with(StepUpBffApiTest.satish())).andReturn().getResponse();
    }

    private static String frames(MockHttpServletResponse stream) throws Exception {
        return stream.getContentAsString().replace(":connected\n\n", "");
    }

    /** An order event of version 2: the creditor is a masked summary and there is no creditor account id. */
    private static String v2(String type, String paymentId, String paymentType, String status, String reasonCode) {
        return event("payments.order." + type + ".v2", "\"paymentId\":\"" + paymentId + "\",\"partyId\":\"C-1001\",\"paymentType\":\"" + paymentType
                + "\",\"status\":\"" + status + "\",\"debtorAccountId\":\"100-200001-1\",\"creditor\":{\"kind\":\"ACCOUNT\",\"maskedIdentifier\":\"****9012\"},"
                + "\"amount\":{\"currency\":\"SGD\",\"amountMinor\":12050}" + (reasonCode == null ? "" : ",\"reasonCode\":\"" + reasonCode + "\""));
    }

    /** The version 1 event that payments publishes beside a settled, refused or failed one. */
    private static String v1(String type, String paymentId, String paymentType, String status, String reasonCode) {
        return event("payments.order." + type + ".v1", "\"paymentId\":\"" + paymentId + "\",\"partyId\":\"C-1001\",\"paymentType\":\"" + paymentType
                + "\",\"status\":\"" + status + "\",\"debtorAccountId\":\"100-200001-1\",\"creditorAccountId\":\"0123456789\","
                + "\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":12050}"
                + (reasonCode == null ? "" : ",\"reasonCode\":\"" + reasonCode + "\",\"reasonMessage\":\"internal text\""));
    }

    private static String event(String type, String data) {
        return "{\"specversion\":\"1.0\",\"type\":\"" + type + "\",\"tenantid\":\"bank-a\",\"time\":\"2026-12-24T02:00:03Z\",\"data\":{" + data + "}}";
    }

    private static String tracked(String paymentId, String partyId) {
        return event("payments.order.tracked.v1", "\"paymentId\":\"" + paymentId + "\",\"partyId\":\"" + partyId
                + "\",\"step\":\"IN_PROGRESS\",\"sequence\":2,\"trackedAt\":\"2026-12-24T02:00:03Z\",\"agentName\":\"Chase\"");
    }

    @Test
    void everyPaymentNotSentSendsTheSameSingleUpdate() throws Exception {
        MockHttpServletResponse refused = openStream();
        listener.onEvent(v2("rejected", "pmt_A", "SG_FAST_ACCOUNT", "REJECTED", "HUB_REJECTED"));
        listener.onEvent(v1("rejected", "pmt_A", "SG_FAST_ACCOUNT", "REJECTED", "HUB_REJECTED"));
        listener.onEvent(v2("compensated", "pmt_A", "SG_FAST_ACCOUNT", "REJECTED", "HUB_REJECTED"));
        MockHttpServletResponse failed = openStream();
        listener.onEvent(v2("failed", "pmt_B", "SG_FAST_ACCOUNT", "FAILED", "HUB_REJECTED"));
        listener.onEvent(v1("rejected", "pmt_B", "SG_FAST_ACCOUNT", "REJECTED", "HUB_REJECTED"));
        MockHttpServletResponse blocked = openStream();
        listener.onEvent(v2("blocked", "pmt_C", "SG_FAST_ACCOUNT", "BLOCKED", "PAYMENT_BLOCKED"));
        MockHttpServletResponse noCode = openStream();
        listener.onEvent(v2("blocked", "pmt_D", "SG_FAST_ACCOUNT", "BLOCKED", null));

        String expected = only("pmt_A", frames(refused));
        assertThat(expected).containsOnlyOnce("event:payment.status").contains("\"status\":\"REJECTED\"", "\"reasonCode\":\"PAYMENT_DECLINED\"");
        assertThat(only("pmt_B", frames(failed))).isEqualTo(expected.replace("pmt_A", "pmt_B"));
        assertThat(only("pmt_C", frames(blocked))).isEqualTo(expected.replace("pmt_A", "pmt_C"));
        assertThat(only("pmt_D", frames(noCode))).isEqualTo(expected.replace("pmt_A", "pmt_D"));
    }

    /** The frames of one payment: a stream opened earlier also gets the later payments of the customer. */
    private static String only(String paymentId, String frames) {
        StringBuilder out = new StringBuilder();
        for (String f : frames.split("(?<=\n\n)")) {
            if (f.contains("\"" + paymentId + "\"")) {
                out.append(f);
            }
        }
        return out.toString();
    }

    /** A refusal the customer may read keeps its own code and words, on the stream and on the payment read. */
    @Test
    void aPaymentTypeTheBankStoppedKeepsItsOwnWords() throws Exception {
        String words = "This payment type is not available right now. Nothing was sent. Try another way to pay.";
        MockHttpServletResponse stream = openStream();
        listener.onEvent(v2("rejected", "pmt_S", "SG_FAST_ACCOUNT", "REJECTED", "PAYMENT_TYPE_SUSPENDED"));
        assertThat(frames(stream)).contains("\"reasonCode\":\"PAYMENT_TYPE_SUSPENDED\"", words);

        when(process.find("bank-a", "C-1001", "pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFS")).thenReturn(Optional.of(new PaymentStatus("pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFS",
                State.REJECTED, "SG_FAST_ACCOUNT", "100-200001-1", null, Money.ofMinor("SGD", 12050), null, "PAYMENT_TYPE_SUSPENDED", null, null, null, null)));
        assertThat(mvc.perform(get("/v1/payments/pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFS").with(StepUpBffApiTest.satish())).andReturn().getResponse().getContentAsString())
                .contains("\"reasonCode\":\"PAYMENT_TYPE_SUSPENDED\"", words);
    }

    @Test
    void aPaymentInProgressSendsNothingUntilItNeedsTheCustomerOrEnds() throws Exception {
        MockHttpServletResponse stream = openStream();
        listener.onEvent(v2("validated", "pmt_E", "SG_FAST_ACCOUNT", "VALIDATED", null));
        listener.onEvent(v2("screened", "pmt_F", "SG_FAST_ACCOUNT", "PENDING_REVIEW", null));
        assertThat(frames(stream)).isEmpty();
    }

    @Test
    void aNewTrackingStepReachesTheOpenStreamOfItsOwnerOnlyAndCarriesNothingButThePayment() throws Exception {
        MockHttpServletResponse stream = openStream();
        listener.onEvent(tracked("pmt_G", "C-2002"));
        assertThat(frames(stream)).isEmpty();
        listener.onEvent(tracked("pmt_G", "C-1001"));
        assertThat(frames(stream)).isEqualTo("event:payment.tracking\ndata: {\"paymentId\":\"pmt_G\"}\n\n");
    }

    @ParameterizedTest
    @CsvSource({"INTERNAL_TRANSFER,OWN_TRANSFER", "SG_INTERNAL_OWN,OWN_TRANSFER", "SG_FAST_ACCOUNT,SG_FAST_ACCOUNT", "SG_FAST,SG_FAST_ACCOUNT", "SG_BILL,SG_FAST_ACCOUNT",
        "SG_P2P,PAYNOW_PROXY", "SG_FAMILY_ALLOWANCE,PAYNOW_PROXY", "SG_SWIFT_OUT,SG_FAST_ACCOUNT", "SG_XB_PAYNOW,SG_FAST_ACCOUNT"})
    void anUpdateCarriesTheTypeThePaymentReadShows(String paymentType, String shown) throws Exception {
        MockHttpServletResponse stream = openStream();
        listener.onEvent(v1("completed", "pmt_H", paymentType, "COMPLETED", null));
        assertThat(frames(stream)).contains("\"type\":\"" + shown + "\"");
        assertThat(frames(stream).contains("\"channelType\":\"FAMILY_ALLOWANCE\"")).isEqualTo(paymentType.equals("SG_FAMILY_ALLOWANCE"));
    }

    @Test
    void aScannedQrReadsAsAQrAndStillArrivesWhenThePaymentCannotBeRead() throws Exception {
        when(process.find("bank-a", "C-1001", "pmt_I")).thenReturn(Optional.of(new PaymentStatus("pmt_I", State.PENDING, "SGQR", "100-200001-1", null,
                Money.ofMinor("SGD", 12050), null, null, null, null, null, null)));
        MockHttpServletResponse stream = openStream();
        listener.onEvent(v1("completed", "pmt_I", "SG_P2P", "COMPLETED", null));
        assertThat(frames(stream)).contains("\"status\":\"COMPLETED\"", "\"type\":\"SGQR\"");

        when(process.find(any(), any(), any())).thenThrow(new Unavailable("down", null));
        MockHttpServletResponse later = openStream();
        listener.onEvent(v1("completed", "pmt_J", "SG_P2P", "COMPLETED", null));
        assertThat(frames(later)).contains("\"status\":\"COMPLETED\"", "\"type\":\"PAYNOW_PROXY\"");
    }
}
