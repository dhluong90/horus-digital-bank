package com.horus.bap.paymentsbff.adapter.out.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentsbff.domain.model.PaymentTypeStatus;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** The payment types payments answers with, and the PayNow kinds each one takes, which an older payments does not give (#682, #695). */
@ExtendWith(OutputCaptureExtension.class)
class RestPaymentsGatewayPaymentTypesTest {

    private static RestPaymentsGateway answering(String body) {
        var builder = RestClient.builder().baseUrl("http://payments");
        MockRestServiceServer.bindTo(builder).build().expect(ExpectedCount.manyTimes(), requestTo("http://payments/api/v2/payment-types"))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
        return new RestPaymentsGateway(builder.build(), JsonMapper.builder().build(),
                new ServiceTokenProvider(null, "payments-bff-svc", null, RestClient.builder(), Clock.systemUTC()));
    }

    @Test
    void theKindsOfEachTypeAreReadAndOneTypeWithNoneIsNoCauseForAWarning(CapturedOutput output) {
        var types = answering("""
                {"data":[{"paymentType":"SG_P2P","serviceLevel":"INSTANT","available":true,"proxyMethods":["PAYNOW_MOBILE","SGQR"]},
                         {"paymentType":"OWN_TRANSFER","serviceLevel":"INSTANT","available":false}]}""").listPaymentTypes("bank-a", "C-1001");
        assertThat(types).isEqualTo(Map.of("SG_P2P", new PaymentTypeStatus(true, List.of("PAYNOW_MOBILE", "SGQR")),
                "OWN_TRANSFER", new PaymentTypeStatus(false, List.of())));
        assertThat(output.getAll()).doesNotContain("proxyMethods");
    }

    @Test
    void anOlderPaymentsWithoutTheKindsStillGivesItsTypesAndIsLoggedOnce(CapturedOutput output) {
        RestPaymentsGateway gateway = answering("""
                {"data":[{"paymentType":"SG_P2P","serviceLevel":"INSTANT","available":true}]}""");
        for (int i = 0; i < 3; i++) {
            assertThat(gateway.listPaymentTypes("bank-a", "C-1001")).isEqualTo(Map.of("SG_P2P", new PaymentTypeStatus(true, List.of())));
        }
        assertThat(output.getAll()).containsOnlyOnce("gives no proxyMethods for any type");
    }
}
