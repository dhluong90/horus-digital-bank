package com.horus.bap.paymentsbff;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.session.SessionStore;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Refused;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Started;
import com.horus.bap.paymentsbff.domain.model.OverseasView;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus.State;
import java.time.Instant;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** A payment abroad through the BFF (M6, #338): the shape check, the pass-through, the fixed wording and the masked read back. payment-process is faked. */
@SpringBootTest(properties = {"spring.kafka.listener.auto-startup=false"})
@AutoConfigureMockMvc
class OverseasPaymentsBffApiTest {

    static final String SPEC = "api/openapi.yaml";
    static final String PMT = "pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA";
    static final String FROM = "100-200001-1";

    static final String SWIFT = "{\"type\":\"SG_SWIFT_OUT\",\"fromAccountId\":\"" + FROM + "\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":134250},"
            + "\"creditorAccount\":{\"kind\":\"OVERSEAS\",\"country\":\"US\",\"beneficiary\":{\"name\":\"Anand Kumar\",\"accountNumber\":\"123456789012\"},"
            + "\"bank\":{\"bic\":\"CHASUS33\"},\"quoteId\":\"fxq_01JZ9K3Q7M8T3V5R4N6P2B1CFA\","
            + "\"creditAmount\":{\"currency\":\"USD\",\"amountMinor\":100000},\"chargeBearer\":\"SHA\",\"purposeCode\":\"FAMT\"}}";

    @Autowired MockMvc mvc;
    @MockitoBean PaymentProcess process;
    @MockitoBean SessionStore store;
    @MockitoBean JwtDecoder decoder;

    @Test
    void satishsSwiftOrderToTheUsReachesTheProcessAsTypedWithHisKey() throws Exception {
        when(process.start(any(), any(), eq("k-swift"), any())).thenReturn(new Started(PMT, State.PENDING, false));
        mvc.perform(post("/v1/payments").with(StepUpBffApiTest.satish()).header("Idempotency-Key", "k-swift").contentType(MediaType.APPLICATION_JSON).content(SWIFT))
                .andExpect(status().isAccepted()).andExpect(openApi().isValid(SPEC)).andExpect(header().string("Location", "/v1/payments/" + PMT));
        var sent = ArgumentCaptor.forClass(PaymentProcess.Start.class);
        verify(process).start(eq("bank-a"), eq("C-1001"), eq("k-swift"), sent.capture());
        PaymentProcess.Start s = sent.getValue();
        assertThat(s.type()).isEqualTo("SG_SWIFT_OUT");
        assertThat(s.toAccountId()).isNull();
        assertThat(s.amount()).isEqualTo(Money.ofMinor("SGD", 134250));
        var o = s.creditor().overseas();
        assertThat(o.country()).isEqualTo("US");
        assertThat(o.beneficiary()).containsEntry("accountNumber", "123456789012").containsEntry("name", "Anand Kumar");
        assertThat(o.bank()).containsEntry("bic", "CHASUS33");
        assertThat(o.quoteId()).isEqualTo("fxq_01JZ9K3Q7M8T3V5R4N6P2B1CFA");
        assertThat(o.creditAmount()).isEqualTo(Money.ofMinor("USD", 100000));
        assertThat(o.chargeBearer()).isEqualTo("SHA");
        assertThat(o.purposeCode()).isEqualTo("FAMT");
        // Whatever a log prints about the order, the beneficiary is not in it.
        assertThat(s.toString()).doesNotContain("Anand").doesNotContain("123456789012");
        assertThat(s.creditor().toString()).doesNotContain("Anand").doesNotContain("123456789012");
    }

    @Test
    void aTenantInTheBodyIsNotTrustedAndTheTokensOneIsUsed() throws Exception {
        when(process.start(any(), any(), any(), any())).thenReturn(new Started(PMT, State.PENDING, false));
        mvc.perform(post("/v1/payments").with(StepUpBffApiTest.satish()).header("Idempotency-Key", "k-t").contentType(MediaType.APPLICATION_JSON)
                .content(SWIFT.replaceFirst("\\}$", ",\"tenantId\":\"bank-z\"}"))).andExpect(status().isAccepted());
        verify(process).start(eq("bank-a"), eq("C-1001"), eq("k-t"), any());
    }

    @Test
    void aReplayOfTheSameKeyReturnsTheFirstResultMarkedAsReplayed() throws Exception {
        when(process.start(any(), any(), eq("k-r"), any())).thenReturn(new Started(PMT, State.PENDING, true));
        mvc.perform(post("/v1/payments").with(StepUpBffApiTest.satish()).header("Idempotency-Key", "k-r").contentType(MediaType.APPLICATION_JSON).content(SWIFT))
                .andExpect(status().isAccepted()).andExpect(header().string("Idempotency-Replayed", "true")).andExpect(jsonPath("$.paymentId").value(PMT));
    }

    @Test
    void aCrossBorderPayNowOrderCarriesTheProxyLookupInsideTheCreditor() throws Exception {
        when(process.start(any(), any(), eq("k-pn"), any())).thenReturn(new Started(PMT, State.PENDING, false));
        String body = "{\"type\":\"SG_XB_PAYNOW\",\"fromAccountId\":\"" + FROM + "\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":2000},"
                + "\"creditorAccount\":{\"kind\":\"OVERSEAS\",\"country\":\"IN\",\"beneficiary\":{\"name\":\"Priya Nair\"},\"proxyLookupId\":\"lku_1\","
                + "\"quoteId\":\"fxq_2\",\"creditAmount\":{\"currency\":\"INR\",\"amountMinor\":120000}}}";
        mvc.perform(post("/v1/payments").with(StepUpBffApiTest.satish()).header("Idempotency-Key", "k-pn").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted()).andExpect(openApi().isValid(SPEC));
        var sent = ArgumentCaptor.forClass(PaymentProcess.Start.class);
        verify(process).start(any(), any(), eq("k-pn"), sent.capture());
        assertThat(sent.getValue().creditor().overseas().proxyLookupId()).isEqualTo("lku_1");
        assertThat(sent.getValue().proxyLookupId()).isNull();
    }

    @Test
    void everyBadShapeIs422BeforeAnyCall() throws Exception {
        String[] bad = {
            SWIFT.replace("\"kind\":\"OVERSEAS\",", ""),
            SWIFT.replace("\"country\":\"US\",", ""),
            SWIFT.replace("\"quoteId\":\"fxq_01JZ9K3Q7M8T3V5R4N6P2B1CFA\",", ""),
            SWIFT.replace("\"creditAmount\":{\"currency\":\"USD\",\"amountMinor\":100000}", "\"creditAmount\":{\"currency\":\"USD\",\"amountMinor\":0}"),
            SWIFT.replace("\"kind\":\"OVERSEAS\",", "\"kind\":\"OVERSEAS\",\"accountNumber\":\"123\","),
            SWIFT.replaceFirst("\"type\":\"SG_SWIFT_OUT\",", "\"type\":\"SG_SWIFT_OUT\",\"toAccountId\":\"100-200002-9\","),
            SWIFT.replaceFirst("\"type\":\"SG_SWIFT_OUT\",", "\"type\":\"SG_SWIFT_OUT\",\"payeeId\":\"pye_1\","),
            SWIFT.replaceFirst("\"type\":\"SG_SWIFT_OUT\",", "\"type\":\"SG_SWIFT_OUT\",\"lookupId\":\"lku_1\","),
            SWIFT.replace("SG_SWIFT_OUT", "SG_FAST_ACCOUNT"),
            SWIFT.replace("SG_SWIFT_OUT", "OWN_TRANSFER"),
        };
        int i = 0;
        for (String body : bad) {
            mvc.perform(post("/v1/payments").with(StepUpBffApiTest.satish()).header("Idempotency-Key", "k-bad-" + i++).contentType(MediaType.APPLICATION_JSON)
                    .content(body)).andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        }
        verifyNoInteractions(process);
    }

    @Test
    void aBeneficiaryOrBankThatIsTooBigOrTooDeepIs400BeforeAnyCall() throws Exception {
        String many = IntStream.range(0, 17).mapToObj(i -> "\"k" + i + "\":\"v\"").collect(Collectors.joining(","));
        String[] bad = {
            SWIFT.replaceFirst("\"beneficiary\":\\{", "\"beneficiary\":{" + many + ","),
            SWIFT.replaceFirst("\"beneficiary\":\\{", "\"beneficiary\":{\"a\":{\"b\":{\"c\":{\"d\":1}}},"),
            SWIFT.replaceFirst("\"beneficiary\":\\{", "\"beneficiary\":{\"note\":\"" + "x".repeat(257) + "\","),
            SWIFT.replaceFirst("\"bank\":\\{", "\"bank\":{" + many + ","),
        };
        int i = 0;
        for (String body : bad) {
            mvc.perform(post("/v1/payments").with(StepUpBffApiTest.satish()).header("Idempotency-Key", "k-big-" + i++).contentType(MediaType.APPLICATION_JSON)
                    .content(body)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        }
        verifyNoInteractions(process);
    }

    @Test
    void aSwiftOrderWithoutAKindAtAllIsRefused() throws Exception {
        String body = SWIFT.replaceFirst(",\"creditorAccount\":\\{.*\\}\\}$", "}");
        mvc.perform(post("/v1/payments").with(StepUpBffApiTest.satish()).header("Idempotency-Key", "k-nokind").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void theProcessRefusalsOfAnOverseasOrderShowTheFixedWordsAndNoUpstreamText() throws Exception {
        String[][] cases = {{"CREDITOR_KIND_NOT_ALLOWED", "CREDITOR_KIND_NOT_ALLOWED", "This payment cannot be sent to that kind of beneficiary."},
            {"FX_QUOTE_EXPIRED", "FX_QUOTE_EXPIRED", "The rate has run out."}, {"FX_QUOTE_UNKNOWN", "FX_QUOTE_UNKNOWN", "We do not have that rate any more."},
            {"FX_QUOTE_USED", "FX_QUOTE_USED", "This rate was already used."}, {"PURPOSE_NOT_ALLOWED", "PURPOSE_NOT_ALLOWED", "That reason is not offered"},
            {"NOT_SCREENED", "PAYMENT_DECLINED", "The payment could not be completed."},
            {"FX_QUOTE_FROM_THE_FUTURE", "PAYMENT_DECLINED", "The payment could not be completed."}};
        int i = 0;
        for (String[] c : cases) {
            String key = "k-ref-" + i++;
            when(process.start(any(), any(), eq(key), any())).thenThrow(new Refused(422, c[0], "upstream said: Anand Kumar on list OFAC-77 at 123456789012"));
            mvc.perform(post("/v1/payments").with(StepUpBffApiTest.satish()).header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(SWIFT))
                    .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value(c[1]))
                    .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.startsWith(c[2])))
                    .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("OFAC"))))
                    .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsStringIgnoringCase("screen"))));
        }
    }

    @Test
    void aRejectedOverseasCaseReadsBackWithTheSameWordsAndANotScreenedCaseNeverNamesScreening() throws Exception {
        for (String[] c : new String[][] {{"FX_QUOTE_EXPIRED", "FX_QUOTE_EXPIRED"}, {"NOT_SCREENED", "PAYMENT_DECLINED"}, {"SCREENING_UNAVAILABLE", "PAYMENT_DECLINED"}}) {
            when(process.find("bank-a", "C-1001", PMT)).thenReturn(Optional.of(new PaymentStatus(PMT, State.REJECTED, "SG_SWIFT_OUT", FROM, null,
                    Money.ofMinor("SGD", 134250), null, c[0], null, null, Instant.parse("2026-12-10T09:00:00Z"), Instant.parse("2026-12-10T09:00:02Z"))));
            mvc.perform(get("/v1/payments/" + PMT).with(StepUpBffApiTest.satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                    .andExpect(jsonPath("$.type").value("SG_FAST_ACCOUNT")).andExpect(jsonPath("$.reasonCode").value(c[1]))
                    .andExpect(jsonPath("$.reasonMessage").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsStringIgnoringCase("screen"))));
        }
    }

    @Test
    void aPendingOverseasOrderShowsTheMaskedBeneficiaryAndACaseVersionAndNothingElse() throws Exception {
        var view = new OverseasView("US", "CHASUS33", "A*** K***", "***9012", "fxq_1", Money.ofMinor("USD", 100000));
        when(process.find("bank-a", "C-1001", PMT)).thenReturn(Optional.of(new PaymentStatus(PMT, State.PENDING_AUTH, "SG_SWIFT_OUT", FROM, null,
                Money.ofMinor("SGD", 134250), null, null, null, null, Instant.parse("2026-12-10T09:00:00Z"), null, PaymentStatus.SIGNING, null, null,
                null, null, view)));
        String json = mvc.perform(get("/v1/payments/" + PMT).with(StepUpBffApiTest.satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.creditor.nameMasked").value("A*** K***")).andExpect(jsonPath("$.creditor.accountMasked").value("***9012"))
                .andExpect(jsonPath("$.creditor.country").value("US")).andExpect(jsonPath("$.creditor.creditAmount.amountMinor").value(100000))
                .andExpect(jsonPath("$.creditor.caseVersion").value(view.caseVersion(PMT, "SG_SWIFT_OUT", Money.ofMinor("SGD", 134250))))
                .andReturn().getResponse().getContentAsString();
        assertThat(json).doesNotContain("creditorRef").doesNotContain("OVERSEAS1").doesNotContain("igest");
    }

    /** The app opens a finished payment abroad again from Activity, days later: the payee and what they get must still be there (#658). */
    @Test
    void aCompletedOverseasPaymentStillReadsBackTheMaskedBeneficiaryAndWhatTheyGet() throws Exception {
        var view = new OverseasView("US", "CHASUS33", "A*** K***", "***9012", "fxq_1", Money.ofMinor("USD", 100000));
        when(process.find("bank-a", "C-1001", PMT)).thenReturn(Optional.of(new PaymentStatus(PMT, State.COMPLETED, "SG_SWIFT_OUT", FROM, null,
                Money.ofMinor("SGD", 134250), null, null, null, null, Instant.parse("2026-12-10T09:00:00Z"), Instant.parse("2026-12-10T09:00:05Z"),
                null, null, null, null, null, view)));
        mvc.perform(get("/v1/payments/" + PMT).with(StepUpBffApiTest.satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("COMPLETED")).andExpect(jsonPath("$.creditor.nameMasked").value("A*** K***"))
                .andExpect(jsonPath("$.creditor.creditAmount.currency").value("USD")).andExpect(jsonPath("$.creditor.creditAmount.amountMinor").value(100000));
    }

    /** #744: the two bodies the app really sends, both valid against the contract and passed on: a PayNow link without a name, and a masked one. */
    @Test
    void theAppsBodiesWithoutAFullNameFitTheContractAndReachTheProcess() throws Exception {
        String money = "\"fromAccountId\":\"" + FROM + "\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":10250},";
        String link = "{\"type\":\"SG_XB_PAYNOW\"," + money + "\"creditorAccount\":{\"kind\":\"OVERSEAS\",\"country\":\"IN\","
                + "\"beneficiary\":{\"proxy\":{\"method\":\"XB_PROXY\",\"value\":\"+919876543210\"}},\"quoteId\":\"fxq_1\","
                + "\"creditAmount\":{\"currency\":\"INR\",\"amountMinor\":637200},\"chargeBearer\":\"SHA\",\"proxyLookupId\":\"pxl_1\"}}";
        String ownBank = "{\"type\":\"SG_FAST_ACCOUNT\"," + money
                + "\"creditorAccount\":{\"accountNumber\":\"100-300001-5\",\"bankCode\":\"HORUSSGSG\",\"name\":\"Rohan N***\"}}";
        when(process.start(any(), any(), any(), any())).thenReturn(new Started(PMT, State.PENDING, false));
        for (String body : new String[] {link, ownBank}) {
            mvc.perform(post("/v1/payments").with(StepUpBffApiTest.satish()).header("Idempotency-Key", "k-" + body.hashCode())
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isAccepted()).andExpect(openApi().isValid(SPEC));
        }
    }

    @Test
    void aNameThatCouldNotBeReadSaysNothingWasSent() throws Exception {
        when(process.start(any(), any(), any(), any())).thenThrow(new com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Refused(503,
                "NAME_CHECK_UNAVAILABLE", "internal"));
        mvc.perform(post("/v1/payments").with(StepUpBffApiTest.satish()).header("Idempotency-Key", "k-503").contentType(MediaType.APPLICATION_JSON).content(SWIFT))
                .andExpect(status().isServiceUnavailable()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("NAME_CHECK_UNAVAILABLE"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("Nothing was sent")));
    }
}
