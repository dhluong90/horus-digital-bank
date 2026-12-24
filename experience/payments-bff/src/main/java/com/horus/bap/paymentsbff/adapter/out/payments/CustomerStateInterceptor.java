package com.horus.bap.paymentsbff.adapter.out.payments;

import com.horus.bap.paymentsbff.domain.model.CustomerState;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

/**
 * Turns every payment state in an answer of the payments service into the one the customer may see ({@link CustomerState}, #661). It sits
 * on the client that all payments gateways share, so a route added later has it without asking. Only the value of a JSON field named
 * {@code status} or {@code state}, or ending in it, can change; every other byte is passed on as it came.
 */
public final class CustomerStateInterceptor implements ClientHttpRequestInterceptor {

    /** A field name followed by an upper-case word. A quote inside a JSON text is escaped, so free text never matches. */
    private static final Pattern STATE = Pattern.compile("(\"(?:\\w*S|s)(?:tatus|tate)\"\\s*:\\s*\")([A-Z_]+)(?=\")");

    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {
        ClientHttpResponse answer = execution.execute(request, body);
        byte[] shown;
        try {
            String text = new String(answer.getBody().readAllBytes(), StandardCharsets.UTF_8);
            shown = STATE.matcher(text).replaceAll(m -> Matcher.quoteReplacement(m.group(1) + CustomerState.of(m.group(2))))
                    .getBytes(StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            answer.close();
            throw e;
        }
        HttpHeaders headers = new HttpHeaders();
        headers.putAll(answer.getHeaders());
        if (headers.containsHeader(HttpHeaders.CONTENT_LENGTH)) {
            headers.setContentLength(shown.length);
        }
        return new Shown(answer, headers, shown);
    }

    private record Shown(ClientHttpResponse answer, HttpHeaders headers, byte[] bytes) implements ClientHttpResponse {

        @Override
        public HttpStatusCode getStatusCode() throws IOException {
            return answer.getStatusCode();
        }

        @Override
        public String getStatusText() throws IOException {
            return answer.getStatusText();
        }

        @Override
        public void close() {
            answer.close();
        }

        @Override
        public InputStream getBody() {
            return new ByteArrayInputStream(bytes);
        }

        @Override
        public HttpHeaders getHeaders() {
            return headers;
        }
    }
}
