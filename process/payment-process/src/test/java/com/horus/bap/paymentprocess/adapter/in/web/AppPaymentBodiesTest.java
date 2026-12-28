package com.horus.bap.paymentprocess.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.paymentprocess.adapter.in.web.Dtos.Accepted;
import com.horus.bap.paymentprocess.adapter.in.web.Dtos.PaymentCommand;
import com.horus.bap.paymentprocess.application.port.out.BillReferenceCipher;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway;
import com.horus.bap.paymentprocess.application.service.PayeeNames;
import com.horus.bap.paymentprocess.application.service.StartTokenPolicy;
import com.horus.bap.paymentprocess.config.NewDeviceProperties;
import java.time.Clock;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.oauth2.jwt.Jwt;
import tools.jackson.databind.json.JsonMapper;

/** The bodies the customer app really sends, as the payment BFF passes them on: the app knows the payee's name only masked, or not at all. */
class AppPaymentBodiesTest {

    /** PayAccount.tsx: a customer of this bank, with the name the name check answered. */
    static final String OWN_BANK_ACCOUNT = """
            {"paymentType":"SG_FAST_ACCOUNT","debtorAccountId":"100-200001-1",
             "creditorAccount":{"accountNumber":"100-300001-5","bankCode":"HORUSSGSG","name":"Rohan N***"},
             "instructedAmount":{"currency":"SGD","amountMinor":2500},"channel":"MOBILE"}""";

    /** overseas/logic.ts creditorOf: a PayNow link abroad has the name check and no name. */
    static final String PAYNOW_ABROAD = """
            {"paymentType":"SG_XB_PAYNOW","debtorAccountId":"100-200001-1",
             "creditorAccount":{"kind":"OVERSEAS","country":"IN","beneficiary":{"proxy":{"method":"XB_PROXY","value":"+919876543210"}},
                                "quoteId":"fxq_1","creditAmount":{"currency":"INR","amountMinor":637200},"chargeBearer":"SHA","proxyLookupId":"pxl_1"},
             "instructedAmount":{"currency":"SGD","amountMinor":10250},"channel":"MOBILE"}""";

    private final StartTokenPolicy tokens = mock(StartTokenPolicy.class);
    private final IdempotentExecutor idempotent = mock(IdempotentExecutor.class);
    private final BillReferenceCipher cipher = mock(BillReferenceCipher.class);

    @Test
    void aCustomerOfThisBankIsPaidByAccountNumberWithTheNameTheAppShows() {
        assertThat(start(OWN_BANK_ACCOUNT)).isEqualTo(202);
    }

    @Test
    void aPayNowLinkAbroadIsPaidWithItsNameCheckAndNoName() {
        assertThat(start(PAYNOW_ABROAD)).isEqualTo(202);
    }

    @Test
    void thePayeesNameIsReadBeforeTheTransactionOpensAndNotForAReplay() {
        var store = mock(com.horus.bap.commons.web.Idempotency.class);
        var transactions = mock(org.springframework.transaction.PlatformTransactionManager.class);
        var payments = mock(com.horus.bap.paymentprocess.application.port.in.PaymentUseCase.class);
        var executor = new IdempotentExecutor(store, new org.springframework.transaction.support.TransactionTemplate(transactions), JsonMapper.builder().build());
        java.util.function.Supplier<Integer> pay = () -> executor.execute("bank-a", "startPayment:C-1001", "k-1", "{}", 202, String.class,
                () -> payments.prepare(null), prepared -> { payments.start(prepared); return "pmt_1"; }).status();

        when(store.claim(anyString(), anyString(), anyString(), anyString())).thenReturn(new com.horus.bap.commons.web.Idempotency.Claim(false, 0, null));
        assertThat(pay.get()).isEqualTo(202);
        var order = org.mockito.Mockito.inOrder(payments, transactions);
        order.verify(payments).prepare(null);
        order.verify(transactions).getTransaction(any());
        order.verify(payments).start((com.horus.bap.paymentprocess.application.port.in.PaymentUseCase.Prepared) null);

        when(store.claim(anyString(), anyString(), anyString(), anyString())).thenReturn(new com.horus.bap.commons.web.Idempotency.Claim(true, 202, "\"pmt_1\""));
        assertThat(pay.get()).isEqualTo(200);
        org.mockito.Mockito.verify(payments, org.mockito.Mockito.times(1)).prepare(null);
    }

    private int start(String body) {
        when(tokens.verify(any())).thenReturn(new StartTokenPolicy.Verified("bank-a", "C-1001"));
        when(cipher.fingerprint(anyString(), anyString())).thenReturn("fp");
        when(idempotent.execute(anyString(), anyString(), anyString(), anyString(), anyInt(), eq(Accepted.class), any(), any()))
                .thenReturn(new IdempotentExecutor.Result<>(202, new Accepted("pmt_1", "PENDING", null), false));
        PaymentController controller = new PaymentController(null, null, idempotent, null, tokens,
                new NewDeviceProperties(false, 12, 20000, "SGD", "device_id", "http://localhost:8087"), null, null, cipher,
                new PayeeNames(mock(PaymentsGateway.class), mock(CustomerGateway.class), Set.of("HORUSSGSG"), Clock.systemUTC()));
        Jwt token = Jwt.withTokenValue("t").header("alg", "none").claim("azp", "payments-bff").build();
        return controller.start("k-1", JsonMapper.builder().build().readValue(body, PaymentCommand.class), token, new MockHttpServletRequest())
                .getStatusCode().value();
    }
}
