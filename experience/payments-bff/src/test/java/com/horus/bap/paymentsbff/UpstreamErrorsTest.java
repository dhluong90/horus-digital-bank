package com.horus.bap.paymentsbff;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.paymentsbff.adapter.out.UpstreamErrors;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Refused;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Unavailable;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.ObjectMapper;

/** What the BFF tells the app when payments or customer refuse: a short list of codes with fixed wording, and nothing else. */
class UpstreamErrorsTest {

    final ObjectMapper json = new ObjectMapper();

    RestClientResponseException upstream(int status, String code, String detail, HttpHeaders headers) {
        String body = "{\"code\":\"" + code + "\",\"detail\":\"" + detail + "\"}";
        return new RestClientResponseException("x", HttpStatusCode.valueOf(status), "x", headers, body.getBytes(StandardCharsets.UTF_8), null);
    }

    @Test
    void aKnownCodeKeepsItsStatusButGetsFixedWordingNotTheUpstreamDetail() {
        var e = (Refused) UpstreamErrors.of(upstream(422, "PROXY_NOT_FOUND", "Mobile +6587654321 is unknown", new HttpHeaders()), json);
        assertThat(e.code()).isEqualTo("PROXY_NOT_FOUND");
        assertThat(e.status()).isEqualTo(422);
        assertThat(e.getMessage()).doesNotContain("8765").doesNotContain("unknown");
    }

    @Test
    void theQrRulesKeepTheirCodeAndGetFixedWordingThatEchoesNoPayload() {
        for (String code : new String[] {"QR_EXPIRED", "QR_AMOUNT_MISMATCH", "QR_REFERENCE_MISMATCH"}) {
            var e = (Refused) UpstreamErrors.of(upstream(422, code, "000201 KOPI CORNER 4.50", new HttpHeaders()), json);
            assertThat(e.code()).isEqualTo(code);
            assertThat(e.status()).isEqualTo(422);
            assertThat(e.getMessage()).doesNotContain("KOPI").doesNotContain("000201");
        }
    }

    @Test
    void theHubRateLimitBecomesRateLimitedWithItsRetryAfter() {
        HttpHeaders h = new HttpHeaders();
        h.set("Retry-After", "300");
        var e = (Refused) UpstreamErrors.of(upstream(429, "PROXY_LOOKUP_RATE_LIMITED", "x", h), json);
        assertThat(e.code()).isEqualTo("RATE_LIMITED");
        assertThat(e.status()).isEqualTo(429);
        assertThat(e.retryAfterSeconds()).isEqualTo(300);
    }

    @Test
    void anUnlistedCodeAndAnyServerErrorAreJustUnavailable() {
        assertThat(UpstreamErrors.of(upstream(403, "FORBIDDEN", "scope payments:proxy-record missing", new HttpHeaders()), json)).isInstanceOf(Unavailable.class);
        assertThat(UpstreamErrors.of(upstream(500, "INTERNAL", "boom", new HttpHeaders()), json)).isInstanceOf(Unavailable.class);
        assertThat(UpstreamErrors.of(new RestClientResponseException("x", HttpStatusCode.valueOf(400), "x", null, "not json".getBytes(StandardCharsets.UTF_8), null), json))
                .isInstanceOf(Unavailable.class);
    }

    @Test
    void aSlowOrDownHubOnTheNameCheckKeepsItsStatusWithOwnCodeAndNothingElseIsEchoed() {
        var slow = (Refused) UpstreamErrors.of(upstream(504, "HUB_TIMEOUT", "no answer for +6587654321", new HttpHeaders()), json);
        assertThat(slow.code()).isEqualTo("NAME_CHECK_TIMEOUT");
        assertThat(slow.status()).isEqualTo(504);
        assertThat(slow.retryAfterSeconds()).isNull();
        assertThat(slow.getMessage()).contains("Nothing was sent").doesNotContain("8765");

        HttpHeaders h = new HttpHeaders();
        h.set("Retry-After", "5");
        var down = (Refused) UpstreamErrors.of(upstream(503, "HUB_UNAVAILABLE", "x", h), json);
        assertThat(down.code()).isEqualTo("NAME_CHECK_UNAVAILABLE");
        assertThat(down.status()).isEqualTo(503);
        assertThat(down.retryAfterSeconds()).isEqualTo(5);
    }

    @Test
    void aNamedCodeAtTheWrongStatusOrAnUnnamed503StaysUnavailable() {
        assertThat(UpstreamErrors.of(upstream(500, "HUB_TIMEOUT", "x", new HttpHeaders()), json)).isInstanceOf(Unavailable.class);
        assertThat(UpstreamErrors.of(upstream(503, "CORE_UNAVAILABLE", "x", new HttpHeaders()), json)).isInstanceOf(Unavailable.class);
    }

    @Test
    void anAccountWithoutAShowableNameKeepsOneRefusal() {
        var e = (Refused) UpstreamErrors.of(upstream(422, "ACCOUNT_NAME_UNAVAILABLE", "Account 100-300009-0 is CLOSED", new HttpHeaders()), json);
        assertThat(e.code()).isEqualTo("ACCOUNT_NAME_UNAVAILABLE");
        assertThat(e.getMessage()).doesNotContain("CLOSED").doesNotContain("100-300009-0");
    }

    @Test
    void theLimitCodesKeepTheirStatusAndGetFixedWordingWithNoBankFigure() {
        String[][] cases = {{"LIMIT_ABOVE_BANK_MAXIMUM", "422"}, {"LIMIT_TYPE_UNKNOWN", "404"}, {"LIMIT_CHANGED", "409"},
            {"LIMIT_NO_RAISE_WAITING", "409"}, {"STEP_UP_REQUIRED", "422"}};
        for (String[] c : cases) {
            var e = (Refused) UpstreamErrors.of(upstream(Integer.parseInt(c[1]), c[0], "The most you can set is SGD 3,000.00", new HttpHeaders()), json);
            assertThat(e.code()).isEqualTo(c[0]);
            assertThat(e.status()).isEqualTo(Integer.parseInt(c[1]));
            assertThat(e.getMessage()).doesNotContain("3,000");
        }
    }
}
