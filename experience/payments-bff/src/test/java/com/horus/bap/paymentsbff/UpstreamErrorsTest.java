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
}
