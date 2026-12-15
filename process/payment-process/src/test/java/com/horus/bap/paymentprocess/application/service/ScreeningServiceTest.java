package com.horus.bap.paymentprocess.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort.ScreeningDecision;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** #309 D4: Satish moves S$1.00 from Everyday to his own Savings; there is no counterparty name, so nothing is sent to screening. */
class ScreeningServiceTest {

    @Test
    void anOwnTransferIsNotScreenedAndAnswersNone() {
        AtomicInteger calls = new AtomicInteger();
        ScreeningPort port = (tenant, key, request) -> {
            calls.incrementAndGet();
            throw new IllegalStateException("screening must not be called for an own transfer");
        };
        var answer = new ScreeningService(port).screen("bank-a", "pmt_1", "OWN_TRANSFER", "C-1001", "", Money.ofMinor("SGD", 100));
        assertThat(answer.status()).isEqualTo("NONE");
        assertThat(calls).hasValue(0);
    }

    @Test
    void aPayAnyonePaymentIsStillScreenedByTheCreditorName() {
        AtomicInteger calls = new AtomicInteger();
        ScreeningPort port = (tenant, key, request) -> {
            calls.incrementAndGet();
            assertThat(request.counterpartyName()).isEqualTo("Lim Mei Ling");
            return new ScreeningDecision(ScreeningPort.ScreeningStatus.CLEAR, "scr-1", null, 0, null, null, null);
        };
        var answer = new ScreeningService(port).screen("bank-a", "pmt_2", "SG_FAST_ACCOUNT", "C-1001", "Lim Mei Ling",
                Money.ofMinor("SGD", 25_000));
        assertThat(answer.status()).isEqualTo("CLEAR");
        assertThat(calls).hasValue(1);
    }
}
