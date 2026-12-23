package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.adapter.in.process.PaymentProcessSteps;
import com.horus.bap.paymentprocess.application.port.in.ScreeningSteps;
import io.github.dhluong90.bpm.process.spi.HandlerResult;
import io.github.dhluong90.bpm.process.spi.ServiceCall;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** #549 (An F3): an order that is both overseas and proxy has two creditors; it is rejected and the client creditorName is never screened. */
class ScreenStepAmbiguousCreditorTest {

    private final List<String> asked = new ArrayList<>();

    private final ScreeningSteps steps = new ScreeningSteps() {
        @Override
        public Answer screen(String t, String p, String type, String d, String c, String b, String cu, String name, Money a) {
            asked.add("screen:" + name);
            return new Answer("CLEAR", "r");
        }

        @Override
        public Answer screenBiller(String t, String p, String cu, String code, Money a) {
            asked.add("biller");
            return new Answer("CLEAR", "r");
        }

        @Override
        public Answer screenProxy(String t, String p, String cu, String lookup, Money a) {
            asked.add("proxy");
            return new Answer("CLEAR", "r");
        }

        @Override
        public Answer screenOverseas(String t, String p, String cu, String name, Map<String, String> ids, String country, Money a) {
            asked.add("overseas:" + name);
            return new Answer("CLEAR", "r");
        }
    };

    private String statusOf(Map<String, Object> extra) {
        Map<String, Object> in = new LinkedHashMap<>(Map.of("paymentId", "pmt_1", "customerId", "C-1001", "currency", "SGD", "amountMinor", 2500L,
                "creditorName", "Innocent Clean Name"));
        in.putAll(extra);
        HandlerResult r = PaymentProcessSteps.screen(steps).handle(new ServiceCall("bank-a", "inst-1", "case.screen", "pmt_1", "att-1", in));
        return (String) ((HandlerResult.Completed) r).output().get("screeningStatus");
    }

    @Test
    void anOverseasCountryWithAProxyLookupIsRejectedAsAmbiguousAndNothingIsScreened() {
        assertThat(statusOf(Map.of("proxyLookupId", "pxl_1", "creditorCountry", "MY"))).isEqualTo("ERROR");
        assertThat(asked).isEmpty();
    }

    @Test
    void anOverseasKindWithAProxyLookupIsRejectedAsAmbiguousAndNothingIsScreened() {
        assertThat(statusOf(Map.of("proxyLookupId", "pxl_1", "creditorKind", "OVERSEAS"))).isEqualTo("ERROR");
        assertThat(asked).isEmpty();
    }

    @Test
    void aPlainProxyOrderStillScreensTheProxyName() {
        assertThat(statusOf(Map.of("proxyLookupId", "pxl_1"))).isEqualTo("CLEAR");
        assertThat(asked).containsExactly("proxy");
    }
}
