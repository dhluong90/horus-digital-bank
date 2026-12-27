package com.horus.bap.paymentsbff;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.session.SessionStore;
import com.horus.bap.paymentsbff.application.port.out.PayeeDirectory;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Refused;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Start;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Started;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Unavailable;
import com.horus.bap.paymentsbff.application.port.out.PaymentsGateway;
import com.horus.bap.paymentsbff.domain.model.FastParticipant;
import com.horus.bap.paymentsbff.domain.model.Payee;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus.State;
import com.horus.bap.paymentsbff.domain.model.ProxyLookup;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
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

/** The customer routes (name checks, bank list, payees, pay by account) against the OpenAPI contract. Upstream services are faked. */
@SpringBootTest(properties = {"spring.kafka.listener.auto-startup=false"})
@AutoConfigureMockMvc
class CustomerRoutesApiTest {

    static final String SPEC = "api/openapi.yaml";
    static final String PXL = "pxl_01JZ9K3Q7M8T3V5R4N6P2B1CFA";
    static final String PMT = "pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA";
    static final String E = "100-200001-1";
    static final String LOOKUP = "{\"method\":\"PAYNOW_MOBILE\",\"value\":\"+6587654321\"}";
    static final String OTHER_BANK = "{\"type\":\"SG_FAST_ACCOUNT\",\"fromAccountId\":\"" + E
            + "\",\"creditorAccount\":{\"accountNumber\":\"0123456789\",\"bankCode\":\"DBSSSGSG\",\"name\":\"Lim Mei Ling\"},"
            + "\"amount\":{\"currency\":\"SGD\",\"amountMinor\":12000},\"reference\":\"Dinner\"}";

    @Autowired MockMvc mvc;
    @MockitoBean PaymentsGateway payments;
    @MockitoBean PayeeDirectory directory;
    @MockitoBean PaymentProcess process;
    @MockitoBean SessionStore store;
    @MockitoBean JwtDecoder decoder;

    static RequestPostProcessor satish() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1001"))
                .authorities(new SimpleGrantedAuthority("SCOPE_payments:write"), new SimpleGrantedAuthority("SCOPE_payments:read"));
    }

    static ProxyLookup lookup(String party, String status) {
        return new ProxyLookup(PXL, "PAYNOW_MOBILE", "MOBILE", "+65 ****4321", "BEN L*M", false, status, null,
                Instant.parse("2026-12-10T09:15:00Z"), Instant.parse("2026-12-10T09:12:00Z"), null, party);
    }

    @Test
    void aNameCheckTakesTheTenantAndPartyFromTheTokenAndReturnsOnlyTheMaskedName() throws Exception {
        when(payments.createLookup(eq("bank-a"), eq("C-1001"), eq("k1"), eq("PAYNOW_MOBILE"), eq("+6587654321"), isNull()))
                .thenReturn(lookup("C-1001", "PENDING"));
        mvc.perform(post("/v1/payments/proxy-lookups").with(satish()).header("Idempotency-Key", "k1").contentType(MediaType.APPLICATION_JSON)
                        .content(LOOKUP))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.lookupId").value(PXL))
                .andExpect(jsonPath("$.payeeNameMasked").value("BEN L*M")).andExpect(jsonPath("$.accountNumber").doesNotExist())
                .andExpect(jsonPath("$.bankCode").doesNotExist());
    }

    @Test
    void aPartyOrTenantInTheBodyIsIgnored() throws Exception {
        when(payments.createLookup(eq("bank-a"), eq("C-1001"), eq("k1b"), eq("PAYNOW_MOBILE"), eq("+6587654321"), isNull()))
                .thenReturn(lookup("C-1001", "PENDING"));
        mvc.perform(post("/v1/payments/proxy-lookups").with(satish()).header("Idempotency-Key", "k1b").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"method\":\"PAYNOW_MOBILE\",\"value\":\"+6587654321\",\"partyId\":\"C-9999\",\"tenantId\":\"bank-z\"}"))
                .andExpect(status().isOk());
        verify(payments).createLookup("bank-a", "C-1001", "k1b", "PAYNOW_MOBILE", "+6587654321", null);
    }

    @Test
    void aQrNameCheckCarriesTheFixedAmount() throws Exception {
        ProxyLookup qr = new ProxyLookup(PXL, "SGQR", "UEN", "2019****5K", "KOPI CORNER", false, "PENDING",
                new ProxyLookup.Qr("PAYNOW_UEN", "Kopi Corner", Money.ofMinor("SGD", 450), "T-12", true), Instant.parse("2026-12-10T09:15:00Z"),
                Instant.parse("2026-12-10T09:12:00Z"), null, "C-1001");
        when(payments.createLookup(any(), any(), any(), eq("SGQR"), isNull(), eq("000201..."))).thenReturn(qr);
        mvc.perform(post("/v1/payments/proxy-lookups").with(satish()).header("Idempotency-Key", "k2").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"method\":\"SGQR\",\"qrPayload\":\"000201...\"}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.qr.amount.amountMinor").value(450))
                .andExpect(jsonPath("$.qr.amountEditable").value(true));
    }

    @Test
    void aNameCheckNeedsExactlyOneOfValueAndQrPayload() throws Exception {
        for (String body : List.of("{\"method\":\"PAYNOW_MOBILE\"}", "{\"method\":\"SGQR\",\"value\":\"a\",\"qrPayload\":\"b\"}", "{\"value\":\"a\"}")) {
            mvc.perform(post("/v1/payments/proxy-lookups").with(satish()).header("Idempotency-Key", "k3").contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        }
        verifyNoInteractions(payments);
    }

    @Test
    void everyNameCheckErrorHasItsOwnCodeAndNothingTheCustomerTypedIsEchoed() throws Exception {
        String[][] cases = {{"422", "PROXY_NOT_FOUND"}, {"422", "QR_PAYLOAD_INVALID"}, {"422", "QR_PROXY_TYPE_UNSUPPORTED"}, {"422", "QR_EXPIRED"},
                {"422", "PAYMENT_METHOD_UNKNOWN"}, {"422", "IDEMPOTENCY_KEY_REUSE_MISMATCH"}, {"409", "IDEMPOTENCY_IN_FLIGHT"}};
        for (String[] c : cases) {
            org.mockito.Mockito.doThrow(new Refused(Integer.parseInt(c[0]), c[1], "Plain message.", "IDEMPOTENCY_IN_FLIGHT".equals(c[1]) ? 1 : null))
                    .when(payments).createLookup(any(), any(), any(), any(), any(), any());
            mvc.perform(post("/v1/payments/proxy-lookups").with(satish()).header("Idempotency-Key", "k4").contentType(MediaType.APPLICATION_JSON)
                            .content(LOOKUP))
                    .andExpect(status().is(Integer.parseInt(c[0]))).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value(c[1]))
                    .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("8765"))));
        }
    }

    @Test
    void tooManyNameChecksIsRateLimitedWithRetryAfter() throws Exception {
        when(payments.createLookup(any(), any(), any(), any(), any(), any())).thenThrow(new Refused(429, "RATE_LIMITED", "Wait.", 120));
        mvc.perform(post("/v1/payments/proxy-lookups").with(satish()).header("Idempotency-Key", "k5").contentType(MediaType.APPLICATION_JSON)
                        .content(LOOKUP))
                .andExpect(status().isTooManyRequests()).andExpect(openApi().isValid(SPEC)).andExpect(header().string("Retry-After", "120"))
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
    }

    @Test
    void aSlowOrDownNetworkOnTheNameCheckHasItsOwnCodesAndTheAppIsToldNothingWasSent() throws Exception {
        org.mockito.Mockito.doThrow(new Refused(504, "NAME_CHECK_TIMEOUT", "We could not check the name in time. Nothing was sent. Try again in a moment.", null))
                .when(payments).createLookup(any(), any(), any(), any(), any(), any());
        mvc.perform(post("/v1/payments/proxy-lookups").with(satish()).header("Idempotency-Key", "k8").contentType(MediaType.APPLICATION_JSON)
                        .content(LOOKUP))
                .andExpect(status().isGatewayTimeout()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("NAME_CHECK_TIMEOUT"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("Nothing was sent")));
        org.mockito.Mockito.doThrow(new Refused(503, "NAME_CHECK_UNAVAILABLE", "We could not check the name right now. Nothing was sent. Try again in a moment.", 5))
                .when(payments).createLookup(any(), any(), any(), any(), any(), any());
        mvc.perform(post("/v1/payments/proxy-lookups").with(satish()).header("Idempotency-Key", "k9").contentType(MediaType.APPLICATION_JSON)
                        .content(LOOKUP))
                .andExpect(status().isServiceUnavailable()).andExpect(openApi().isValid(SPEC)).andExpect(header().string("Retry-After", "5"))
                .andExpect(jsonPath("$.code").value("NAME_CHECK_UNAVAILABLE"));
    }

    @Test
    void aHarbourBankAccountShowsItsHoldersNameForTheSignedInCustomerAndIsNotCached() throws Exception {
        when(payments.ownBankName("bank-a", "C-1001", "100-300001-5"))
                .thenReturn(new com.horus.bap.paymentsbff.domain.model.OwnBankName("100-300001-5", "Rohan N***"));
        mvc.perform(get("/v1/payments/own-bank-accounts/100-300001-5/holder-name").with(satish()))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.holderName").value("Rohan N***")).andExpect(jsonPath("$.accountNumber").value("100-300001-5"));
    }

    @Test
    void anAccountWithoutAShowableNameAndATooBusyNameCheckAreRefusedPlainly() throws Exception {
        when(payments.ownBankName(any(), any(), eq("100-300009-0")))
                .thenThrow(new Refused(422, "ACCOUNT_NAME_UNAVAILABLE", "We cannot show a name for this account. Check the number."));
        mvc.perform(get("/v1/payments/own-bank-accounts/100-300009-0/holder-name").with(satish()))
                .andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("ACCOUNT_NAME_UNAVAILABLE"));
        when(payments.ownBankName(any(), any(), eq("100-300001-5"))).thenThrow(new Refused(429, "RATE_LIMITED", "Wait.", 40));
        mvc.perform(get("/v1/payments/own-bank-accounts/100-300001-5/holder-name").with(satish()))
                .andExpect(status().isTooManyRequests()).andExpect(openApi().isValid(SPEC)).andExpect(header().string("Retry-After", "40"));
    }

    @Test
    void theHolderNameReadNeedsALoggedInCustomer() throws Exception {
        mvc.perform(get("/v1/payments/own-bank-accounts/100-300001-5/holder-name")).andExpect(status().isUnauthorized());
        verifyNoInteractions(payments);
    }

    @Test
    void aNameCheckWhilePaymentsIsDownIs503() throws Exception {
        when(payments.createLookup(any(), any(), any(), any(), any(), any())).thenThrow(new Unavailable("down", null));
        mvc.perform(post("/v1/payments/proxy-lookups").with(satish()).header("Idempotency-Key", "k6").contentType(MediaType.APPLICATION_JSON)
                        .content(LOOKUP))
                .andExpect(status().isServiceUnavailable()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"));
    }

    @Test
    void confirmingOwnLookupWorksAndReplaysThroughTheCallersKey() throws Exception {
        when(payments.findLookup("bank-a", "C-1001", PXL)).thenReturn(Optional.of(lookup("C-1001", "PENDING")));
        when(payments.confirmLookup("bank-a", "C-1001", "k7", PXL)).thenReturn(lookup("C-1001", "CONFIRMED"));
        mvc.perform(post("/v1/payments/proxy-lookups/" + PXL + ":confirm").with(satish()).header("Idempotency-Key", "k7"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.status").value("CONFIRMED"));
    }

    @Test
    void confirmingSomeoneElsesOrAnUnknownLookupIs404AndNothingIsConfirmed() throws Exception {
        when(payments.findLookup("bank-a", "C-1001", PXL)).thenReturn(Optional.of(lookup("C-2002", "PENDING")));
        mvc.perform(post("/v1/payments/proxy-lookups/" + PXL + ":confirm").with(satish()).header("Idempotency-Key", "k8"))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("PROXY_LOOKUP_NOT_FOUND"));
        when(payments.findLookup("bank-a", "C-1001", PXL)).thenReturn(Optional.empty());
        mvc.perform(post("/v1/payments/proxy-lookups/" + PXL + ":confirm").with(satish()).header("Idempotency-Key", "k8"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("PROXY_LOOKUP_NOT_FOUND"));
        verify(payments, org.mockito.Mockito.never()).confirmLookup(any(), any(), any(), any());
    }

    @Test
    void aUsedOrTimedOutLookupIs409() throws Exception {
        when(payments.findLookup(any(), any(), any())).thenReturn(Optional.of(lookup("C-1001", "PENDING")));
        for (String code : List.of("PROXY_LOOKUP_ALREADY_CONFIRMED", "PROXY_LOOKUP_EXPIRED")) {
            org.mockito.Mockito.doThrow(new Refused(409, code, "Check the name again.")).when(payments).confirmLookup(any(), any(), any(), any());
            mvc.perform(post("/v1/payments/proxy-lookups/" + PXL + ":confirm").with(satish()).header("Idempotency-Key", "k9"))
                    .andExpect(status().isConflict()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value(code));
        }
    }

    @Test
    void theBankListIsReturned() throws Exception {
        when(payments.listParticipants("bank-a", "C-1001", true)).thenReturn(List.of(
                new FastParticipant("DBSSSGSG", "DBS Bank", "DBSSSGSG", "^[0-9]{10}$", 10, 10, true)));
        mvc.perform(get("/v1/payments/fast-participants").param("active", "true").with(satish()))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.data[0].bankName").value("DBS Bank"));
    }

    private static com.horus.bap.paymentsbff.domain.model.PaymentTypeStatus type(boolean available, String... proxyMethods) {
        return new com.horus.bap.paymentsbff.domain.model.PaymentTypeStatus(available, List.of(proxyMethods));
    }

    /** #191: Satish's bank has SG_P2P switched off by an operator; the app gets the seven types in the configured order, the two overseas (#680) and the family allowance (#340) among them. */
    @Test
    void theWaysToPayFollowTheBanksProfileInTheConfiguredOrder() throws Exception {
        when(payments.listPaymentTypes("bank-a", "C-1001")).thenReturn(java.util.Map.of("OWN_TRANSFER", type(true), "SG_FAST_ACCOUNT", type(true),
                "SG_P2P", type(false), "SG_XB_PAYNOW", type(false), "SG_SWIFT_OUT", type(true), "SG_FAMILY_ALLOWANCE", type(true)));
        mvc.perform(get("/v1/payments/methods").with(satish()))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.length()").value(7))
                .andExpect(jsonPath("$.data[0].type").value("OWN_TRANSFER")).andExpect(jsonPath("$.data[0].available").value(true))
                .andExpect(jsonPath("$.data[1].type").value("SG_FAST_ACCOUNT")).andExpect(jsonPath("$.data[1].available").value(true))
                .andExpect(jsonPath("$.data[2].type").value("PAYNOW_PROXY")).andExpect(jsonPath("$.data[2].available").value(false))
                .andExpect(jsonPath("$.data[4].type").value("SGQR")).andExpect(jsonPath("$.data[4].available").value(false))
                .andExpect(jsonPath("$.data[5].type").value("SG_XB_PAYNOW")).andExpect(jsonPath("$.data[5].available").value(false))
                .andExpect(jsonPath("$.data[6].type").value("SG_SWIFT_OUT")).andExpect(jsonPath("$.data[6].available").value(true))
                .andExpect(jsonPath("$.data[3].type").value("FAMILY_ALLOWANCE")).andExpect(jsonPath("$.data[3].available").value(true));
    }

    /** #682: a type the bank added carries its own name and the known way it is paid; the app has its own words for the built-in ones. */
    @Test
    void aTypeAddedByConfigurationCarriesTheBanksNameAndTheWayItIsPaid() throws Exception {
        when(payments.listPaymentTypes("bank-a", "C-1001")).thenReturn(java.util.Map.of("SG_FAMILY_ALLOWANCE", type(true, "PAYNOW_MOBILE", "SGQR"),
                "SG_P2P", type(true, "PAYNOW_MOBILE", "PAYNOW_NRIC", "PAYNOW_UEN", "SGQR")));
        mvc.perform(get("/v1/payments/methods").with(satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data[3].displayName").value("Family allowance"))
                .andExpect(jsonPath("$.data[3].paidLike").value("PAYNOW_PROXY"))
                .andExpect(jsonPath("$.data[3].proxyMethods").value(org.hamcrest.Matchers.contains("PAYNOW_MOBILE")))
                .andExpect(jsonPath("$.data[2].proxyMethods").doesNotExist())
                .andExpect(jsonPath("$.data[2].displayName").doesNotExist())
                .andExpect(jsonPath("$.data[2].paidLike").doesNotExist());
    }

    /** #682: a payments service from before the field names no kinds. PayNow and QR stay as they are; an added type has no list, so the app hides it. */
    @Test
    void anOlderPaymentsWithoutTheKindsKeepsPayNowAndGivesAnAddedTypeNoList() throws Exception {
        when(payments.listPaymentTypes("bank-a", "C-1001")).thenReturn(java.util.Map.of("SG_P2P", type(true), "SG_FAMILY_ALLOWANCE", type(true)));
        mvc.perform(get("/v1/payments/methods").with(satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data[2].type").value("PAYNOW_PROXY")).andExpect(jsonPath("$.data[2].available").value(true))
                .andExpect(jsonPath("$.data[4].type").value("SGQR")).andExpect(jsonPath("$.data[4].available").value(true))
                .andExpect(jsonPath("$.data[3].type").value("FAMILY_ALLOWANCE")).andExpect(jsonPath("$.data[3].proxyMethods").doesNotExist());
    }

    /** #681: the app shows direct debits only when the bank says it offers them. */
    @Test
    void theListSaysThatTheBankOffersDirectDebits() throws Exception {
        when(payments.listPaymentTypes("bank-a", "C-1001")).thenReturn(java.util.Map.of());
        mvc.perform(get("/v1/payments/methods").with(satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.directDebitsOffered").value(true));
    }

    /** #191: a type the profile does not list is not available; payments down is a 503, never an empty list the app would trust. */
    @Test
    void aTypeTheProfileDoesNotKnowIsOffAndAnOutageIs503() throws Exception {
        when(payments.listPaymentTypes("bank-a", "C-1001")).thenReturn(java.util.Map.of("OWN_TRANSFER", type(true)));
        mvc.perform(get("/v1/payments/methods").with(satish())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[1].type").value("SG_FAST_ACCOUNT")).andExpect(jsonPath("$.data[1].available").value(false));

        when(payments.listPaymentTypes("bank-a", "C-1001")).thenThrow(
                com.horus.bap.commons.web.ProblemException.unavailable("SERVICE_UNAVAILABLE", "The payments service is not available."));
        mvc.perform(get("/v1/payments/methods").with(satish())).andExpect(status().isServiceUnavailable())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"));
    }

    @Test
    void payeesAreListedForTheCallerOnly() throws Exception {
        Instant t = Instant.parse("2026-12-01T00:00:00Z");
        when(directory.list("bank-a", "C-1001")).thenReturn(List.of(
                new Payee("pye_1", "C-1001", "Ben Lim", null, null, "MOBILE", "+6587654321", false, t),
                new Payee("pye_2", "C-2002", "Not mine", "acc_x", "DBSSSGSG", null, null, true, t)));
        mvc.perform(get("/v1/payments/payees").with(satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.data[0].name").value("Ben Lim"))
                .andExpect(jsonPath("$.data[0].partyId").doesNotExist());
    }

    @Test
    void aPayeeIsReadAndAnotherPartysPayeeIs404() throws Exception {
        Instant t = Instant.parse("2026-12-01T00:00:00Z");
        when(directory.find("bank-a", "C-1001", "pye_1")).thenReturn(Optional.of(new Payee("pye_1", "C-1001", "Ben Lim", null, null, "MOBILE", "+6587654321", false, t)));
        when(directory.find("bank-a", "C-1001", "pye_2")).thenReturn(Optional.of(new Payee("pye_2", "C-2002", "Not mine", null, null, null, null, true, t)));
        when(directory.find("bank-a", "C-1001", "pye_3")).thenReturn(Optional.empty());
        mvc.perform(get("/v1/payments/payees/pye_1").with(satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC));
        for (String id : List.of("pye_2", "pye_3")) {
            mvc.perform(get("/v1/payments/payees/" + id).with(satish())).andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC))
                    .andExpect(jsonPath("$.code").value("PAYEE_NOT_FOUND"));
        }
    }

    @Test
    void payingAnAccountAtAnotherBankSendsTheCreditorAndNoOwnAccount() throws Exception {
        when(process.start(any(), any(), eq("k10"), any())).thenReturn(new Started(PMT, State.PENDING, false));
        mvc.perform(post("/v1/payments").with(satish()).header("Idempotency-Key", "k10").contentType(MediaType.APPLICATION_JSON).content(OTHER_BANK))
                .andExpect(status().isAccepted()).andExpect(openApi().isValid(SPEC));
        ArgumentCaptor<Start> start = ArgumentCaptor.forClass(Start.class);
        verify(process).start(eq("bank-a"), eq("C-1001"), eq("k10"), start.capture());
        org.assertj.core.api.Assertions.assertThat(start.getValue().creditor().bankCode()).isEqualTo("DBSSSGSG");
        org.assertj.core.api.Assertions.assertThat(start.getValue().toAccountId()).isNull();
    }

    @Test
    void anAccountPaymentWithoutACreditorOrWithBothFormsIsRefusedBeforeAnyCall() throws Exception {
        String none = OTHER_BANK.replaceAll("\"creditorAccount\":\\{[^}]*\\},", "");
        String both = OTHER_BANK.replace("\"creditorAccount\"", "\"toAccountId\":\"100-200002-9\",\"creditorAccount\"");
        for (String body : List.of(none, both)) {
            mvc.perform(post("/v1/payments").with(satish()).header("Idempotency-Key", "k11").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        }
        verifyNoInteractions(process);
    }

    @Test
    void noTokenIs401OnEveryNewRoute() throws Exception {
        mvc.perform(get("/v1/payments/payees")).andExpect(status().isUnauthorized());
        mvc.perform(get("/v1/payments/fast-participants")).andExpect(status().isUnauthorized());
        mvc.perform(get("/v1/payments/methods")).andExpect(status().isUnauthorized());
        mvc.perform(post("/v1/payments/proxy-lookups").header("Idempotency-Key", "k").contentType(MediaType.APPLICATION_JSON).content(LOOKUP))
                .andExpect(status().isUnauthorized());
    }
}
