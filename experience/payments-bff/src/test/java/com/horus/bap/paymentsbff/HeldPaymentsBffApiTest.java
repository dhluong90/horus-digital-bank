package com.horus.bap.paymentsbff;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.session.SessionStore;
import com.horus.bap.paymentsbff.application.port.out.CustomerContacts;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Refused;
import com.horus.bap.paymentsbff.domain.model.CallBackContact;
import com.horus.bap.paymentsbff.domain.model.HeldPayment;
import com.horus.bap.paymentsbff.domain.model.PaymentToConfirm;
import com.horus.bap.paymentsbff.domain.model.PaymentsForCustomer;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus.Hold;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus.State;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * The call-back hold reads (#304, D-105): the held list for Home and Activity (screens 26 and 27) and the contact line of the hold
 * screen (25), against the OpenAPI. Satish Kumar (C-1001, bank-a) has S$1,000.00 held. payment-process and the customer service are faked.
 */
@SpringBootTest(properties = {"spring.kafka.listener.auto-startup=false"})
@AutoConfigureMockMvc
class HeldPaymentsBffApiTest {

    static final String SPEC = "api/openapi.yaml";
    static final String PMT = "pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA";
    static final Instant CALL_BY = Instant.parse("2026-12-15T23:42:00Z");
    static final Instant EXPIRES = Instant.parse("2026-12-16T12:42:00Z");

    @Autowired MockMvc mvc;
    @MockitoBean PaymentProcess process;
    @MockitoBean CustomerContacts contacts;
    @MockitoBean SessionStore store;
    @MockitoBean JwtDecoder decoder;

    static RequestPostProcessor satish() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1001"))
                .authorities(new SimpleGrantedAuthority("SCOPE_payments:write"), new SimpleGrantedAuthority("SCOPE_payments:read"));
    }

    private static HeldPayment held() {
        return new HeldPayment(PMT, "OWN_TRANSFER", "100-200002-9", Money.ofMinor("SGD", 100000), Instant.parse("2026-12-15T12:42:00Z"),
                new Hold(CALL_BY, EXPIRES));
    }

    private static PaymentStatus heldStatus(State state) {
        return new PaymentStatus(PMT, state, "OWN_TRANSFER", "100-200001-1", "100-200002-9", Money.ofMinor("SGD", 100000), null, null, null, null,
                Instant.parse("2026-12-15T12:42:00Z"), null, null, null, new Hold(CALL_BY, EXPIRES));
    }

    @Test
    void satishSeesHisHeldPaymentWithTheTwoTimesAndTheFixedWordsAndNothingAboutWhy() throws Exception {
        when(process.listHeld("bank-a", "C-1001")).thenReturn(new PaymentsForCustomer(List.of(held()), List.of()));
        mvc.perform(get("/v1/payments/held").with(satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].paymentId").value(PMT))
                .andExpect(jsonPath("$.data[0].status").value("PENDING"))
                .andExpect(jsonPath("$.data[0].amount.amountMinor").value(100000))
                .andExpect(jsonPath("$.data[0].hold.callBackBy").value("2026-12-15T23:42:00Z"))
                .andExpect(jsonPath("$.data[0].hold.holdExpiresAt").value("2026-12-16T12:42:00Z"))
                .andExpect(jsonPath("$.data[0].title").value("A payment is on hold"))
                .andExpect(jsonPath("$.data[0].notice").value("If we cannot reach you by {holdExpiresAt}, we will cancel it"))
                .andExpect(jsonPath("$.data[0].hold.contact").doesNotExist())
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.matchesPattern("(?is).*(scam|fraud|risk|score|signal).*"))));
        // The customer and tenant are the token's; the request names neither.
        verify(process).listHeld("bank-a", "C-1001");
    }

    @Test
    void theCustomersPaymentsToConfirmAreListedWithTheirTimeAndNothingAboutWhatCameBefore() throws Exception {
        when(process.listHeld("bank-a", "C-1001")).thenReturn(new PaymentsForCustomer(List.of(), List.of(
                new PaymentToConfirm(PMT, "PAYNOW_PROXY", null, "100-200001-1", null, "T** M** L***", "pay_1", Money.ofMinor("SGD", 25000),
                        Instant.parse("2026-12-28T02:10:00Z"), Instant.parse("2026-12-28T04:10:00Z"), "WAITING"))));
        mvc.perform(get("/v1/payments/held").with(satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.toConfirm[0].paymentId").value(PMT))
                .andExpect(jsonPath("$.toConfirm[0].fromAccountId").value("100-200001-1"))
                .andExpect(jsonPath("$.toConfirm[0].payeeId").value("pay_1"))
                .andExpect(jsonPath("$.toConfirm[0].confirmBy").value("2026-12-28T04:10:00Z"))
                .andExpect(jsonPath("$.toConfirm[0].state").value("WAITING"))
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.matchesPattern("(?is).*(released|review|scam|fraud|risk|hold).*"))));
    }

    @Test
    void aCustomerWithNothingHeldGetsAnEmptyListAndNoBanner() throws Exception {
        when(process.listHeld("bank-a", "C-1001")).thenReturn(PaymentsForCustomer.NONE);
        mvc.perform(get("/v1/payments/held").with(satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void aFailedTokenExchangeIs503AndNothingIsListed() throws Exception {
        doThrow(new Refused(503, "SERVICE_UNAVAILABLE", "x", 2)).when(process).listHeld(any(), any());
        mvc.perform(get("/v1/payments/held").with(satish())).andExpect(status().isServiceUnavailable()).andExpect(header().string("Retry-After", "2"));
    }

    @Test
    void aCallerWithoutTheReadScopeIsForbiddenAndNothingIsRead() throws Exception {
        mvc.perform(get("/v1/payments/held").with(jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1001"))
                .authorities(new SimpleGrantedAuthority("SCOPE_payments:write")))).andExpect(status().isForbidden());
        verifyNoInteractions(process);
    }

    @Test
    void theHoldScreenShowsTheMaskedPhoneAndTheBankNameFromTheCustomerService() throws Exception {
        when(process.find("bank-a", "C-1001", PMT)).thenReturn(Optional.of(heldStatus(State.PENDING)));
        when(contacts.find("bank-a", "C-1001")).thenReturn(Optional.of(new CallBackContact("+65 •••• 0001", "Harbour Bank")));
        mvc.perform(get("/v1/payments/" + PMT).with(satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.hold.callBackBy").value("2026-12-15T23:42:00Z"))
                .andExpect(jsonPath("$.hold.contact.phoneMasked").value("+65 •••• 0001"))
                .andExpect(jsonPath("$.hold.contact.bankName").value("Harbour Bank"));
    }

    @Test
    void whenTheContactCannotBeReadTheHoldStillShowsItsTimes() throws Exception {
        when(process.find("bank-a", "C-1001", PMT)).thenReturn(Optional.of(heldStatus(State.PENDING)));
        when(contacts.find("bank-a", "C-1001")).thenReturn(Optional.empty());
        mvc.perform(get("/v1/payments/" + PMT).with(satish())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.hold.holdExpiresAt").value("2026-12-16T12:42:00Z")).andExpect(jsonPath("$.hold.contact").doesNotExist());
    }

    @Test
    void aPaymentThatIsNotHeldNeverCallsTheCustomerService() throws Exception {
        PaymentStatus plain = new PaymentStatus(PMT, State.COMPLETED, "OWN_TRANSFER", "100-200001-1", "100-200002-9", Money.ofMinor("SGD", 100000),
                null, null, null, null, Instant.parse("2026-12-15T12:42:00Z"), Instant.parse("2026-12-15T12:43:00Z"));
        when(process.find("bank-a", "C-1001", PMT)).thenReturn(Optional.of(plain));
        mvc.perform(get("/v1/payments/" + PMT).with(satish())).andExpect(status().isOk()).andExpect(jsonPath("$.hold").doesNotExist());
        verifyNoInteractions(contacts);
    }
}
