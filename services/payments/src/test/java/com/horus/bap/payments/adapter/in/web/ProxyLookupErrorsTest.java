package com.horus.bap.payments.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.web.ProblemAdvice;
import com.horus.bap.commons.web.ProblemBody;
import com.horus.bap.payments.application.service.NameCheckRequired;
import com.horus.bap.payments.application.service.ProxyLookupMismatch;
import com.horus.bap.payments.application.service.ProxyLookupRateLimited;
import com.horus.bap.payments.application.service.ProxyNotFound;
import com.horus.bap.payments.application.service.QrProxyTypeUnsupported;
import com.horus.bap.payments.domain.model.qr.QrPayloadInvalid;
import com.horus.bap.payments.domain.model.qr.QrPayloadInvalid.Reason;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

/** Every lookup error path answers with a fixed text: no input of the customer comes back (#364). */
class ProxyLookupErrorsTest {

    /** What Satish typed or scanned, and the names the hub or the QR would know. None may come back. */
    private static final List<String> INPUTS = List.of("+6591234567", "S8812345D", "201912345K", "000201010212",
        "KOPI CORNER", "TAN WEI MING", "TAN W** M***", "MOBILE", "NRIC", "UEN", "VPA");

    private final ProxyLookupErrors errors = new ProxyLookupErrors(new ProblemAdvice());
    private final MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/proxy-lookups");

    @Test
    void notFoundIsOneFixedAnswerWhateverTheDirectorySaid() {
        ResponseEntity<ProblemBody> unknown = errors.proxyNotFound(new ProxyNotFound(), request);
        ResponseEntity<ProblemBody> notNameCheckable = errors.proxyNotFound(new ProxyNotFound(), request);

        assertThat(unknown.getStatusCode().value()).isEqualTo(422);
        assertThat(unknown.getBody().code()).isEqualTo("PROXY_NOT_FOUND");
        assertThat(unknown.getBody()).usingRecursiveComparison().ignoringFields("correlationId")
            .isEqualTo(notNameCheckable.getBody());
        assertNoEcho(unknown);
    }

    @Test
    void anInvalidQrNamesOnlyFormatCrcOrLength() {
        for (Reason reason : Reason.values()) {
            ResponseEntity<ProblemBody> answer = errors.qrInvalid(new QrPayloadInvalid(reason), request);
            assertThat(answer.getBody().code()).isEqualTo("QR_PAYLOAD_INVALID");
            assertThat(answer.getBody().violations()).singleElement()
                .satisfies(v -> assertThat(v.code()).isIn("FORMAT", "CRC", "LENGTH"));
            assertNoEcho(answer);
        }
    }

    @Test
    void anUnsupportedQrNeverListsTheSupportedTypes() {
        ResponseEntity<ProblemBody> answer = errors.qrUnsupported(new QrProxyTypeUnsupported(), request);
        assertThat(answer.getBody().code()).isEqualTo("QR_PROXY_TYPE_UNSUPPORTED");
        assertNoEcho(answer);
    }

    @Test
    void theRateLimitAnswerCarriesRetryAfter() {
        ResponseEntity<ProblemBody> answer = errors.rateLimited(new ProxyLookupRateLimited(40), request);
        assertThat(answer.getStatusCode().value()).isEqualTo(429);
        assertThat(answer.getHeaders().getFirst("Retry-After")).isEqualTo("40");
        assertThat(answer.getHeaders().getContentType()).hasToString("application/problem+json");
        assertThat(answer.getBody().code()).isEqualTo("PROXY_LOOKUP_RATE_LIMITED");
        assertNoEcho(answer);
    }

    @Test
    void mismatchAndNameCheckAnswersAreFixed() {
        ResponseEntity<ProblemBody> mismatch = errors.mismatch(new ProxyLookupMismatch(), request);
        ResponseEntity<ProblemBody> nameCheck = errors.nameCheckRequired(new NameCheckRequired(), request);
        assertThat(mismatch.getBody().code()).isEqualTo("PROXY_LOOKUP_MISMATCH");
        assertThat(nameCheck.getBody().code()).isEqualTo("NAME_CHECK_REQUIRED");
        assertNoEcho(mismatch);
        assertNoEcho(nameCheck);
    }

    private static void assertNoEcho(ResponseEntity<ProblemBody> answer) {
        String text = answer.getBody().toString();
        assertThat(INPUTS).allSatisfy(input -> assertThat(text).doesNotContain(input));
    }
}
