package com.horus.bap.paymentsbff;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.session.SessionStore;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.application.port.out.PaymentsGateway;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus.State;
import java.time.Instant;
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

/** #597, AT-02: the read of a settled payment carries the hub's reference, the one the customer quotes to the bank. */
@SpringBootTest(properties = {"spring.kafka.listener.auto-startup=false"})
@AutoConfigureMockMvc
class PaymentHubReferenceBffApiTest {

    static final String SPEC = "api/openapi.yaml";
    static final String PMT = "pmt_01MAH5YN45PZHS2ACK5M05QJZY";

    @Autowired MockMvc mvc;
    @MockitoBean PaymentProcess process;
    @MockitoBean PaymentsGateway payments;
    @MockitoBean SessionStore store;
    @MockitoBean JwtDecoder decoder;

    static RequestPostProcessor satish() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1001"))
                .authorities(new SimpleGrantedAuthority("SCOPE_payments:read"));
    }

    /** S$120.00 to Lim Mei Ling at DBS, account 0123456789. */
    static PaymentStatus toDbs(State state) {
        return new PaymentStatus(PMT, state, "SG_FAST_ACCOUNT", "100-200001-1", null, Money.ofMinor("SGD", 12_000), null, null, null,
                null, Instant.parse("2026-12-23T09:31:00Z"), state == State.COMPLETED ? Instant.parse("2026-12-23T09:31:02Z") : null);
    }

    @Test
    void aSettledPaymentShowsTheHubReference() throws Exception {
        when(process.find("bank-a", "C-1001", PMT)).thenReturn(Optional.of(toDbs(State.COMPLETED)));
        when(payments.hubReference("bank-a", "C-1001", PMT)).thenReturn(Optional.of("HUB-20261223-000002"));

        mvc.perform(get("/v1/payments/" + PMT).with(satish()))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.hubReference").value("HUB-20261223-000002"));
    }

    @Test
    void aPendingPaymentHasNoReferenceAndPaymentsIsNotAsked() throws Exception {
        when(process.find("bank-a", "C-1001", PMT)).thenReturn(Optional.of(toDbs(State.PENDING)));

        mvc.perform(get("/v1/payments/" + PMT).with(satish()))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.hubReference").doesNotExist());
        verify(payments, never()).hubReference(any(), any(), any());
    }

    @Test
    void aSettledPaymentWhoseReferencePaymentsCannotGiveIsStillRead() throws Exception {
        when(process.find("bank-a", "C-1001", PMT)).thenReturn(Optional.of(toDbs(State.COMPLETED)));
        when(payments.hubReference("bank-a", "C-1001", PMT)).thenReturn(Optional.empty());

        mvc.perform(get("/v1/payments/" + PMT).with(satish()))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.hubReference").doesNotExist());
    }
}
