package com.horus.bap.paymentprocess.adapter.out.http;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import java.util.function.Supplier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/** Shared wire shapes and failure translation for the calls to payments, customer and the adapters. */
final class HttpSupport {

    private HttpSupport() {
    }

    record MoneyDto(String currency, long amountMinor) {
        static MoneyDto of(Money m) {
            return m == null ? null : new MoneyDto(m.currency().getCurrencyCode(), m.minorUnits());
        }

        Money toMoney() {
            return Money.ofMinor(currency, amountMinor);
        }
    }

    /** The fields of an RFC 9457 body this service reads. */
    record Problem(String code, String detail, java.util.List<Violation> violations) {
        boolean names(String violation) {
            return violations != null && violations.stream().anyMatch(v -> violation.equals(v.code()));
        }
    }

    record Violation(String field, String code, String message) {
    }

    static RestClient client(RestClient.Builder builder, String baseUrl, DownstreamProperties p) {
        // HTTP/1.1 only: the JDK client otherwise offers an h2c upgrade on POST bodies, which some servers answer with RST_STREAM.
        var http = java.net.http.HttpClient.newBuilder().version(java.net.http.HttpClient.Version.HTTP_1_1)
                .connectTimeout(p.connectTimeout()).build();
        var factory = new org.springframework.http.client.JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(p.readTimeout());
        return builder.baseUrl(baseUrl).requestFactory(factory).build();
    }

    /** Runs a call; connection failures and 5xx become {@link DownstreamUnavailableException}. 4xx are left for the caller. */
    static <T> T call(String what, Supplier<T> call) {
        try {
            return call.get();
        } catch (ResourceAccessException e) {
            throw new DownstreamUnavailableException(what + " did not answer", e);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().is5xxServerError()) {
                throw new DownstreamUnavailableException(what + " answered " + e.getStatusCode().value(), e);
            }
            throw e;
        }
    }

    static boolean is(RestClientResponseException e, int status) {
        HttpStatusCode s = e.getStatusCode();
        return s.value() == status;
    }

    static String correlation() {
        return Correlation.current();
    }

    static void headers(HttpHeaders headers, ServiceTokenProvider tokens, String tenantId, String customerId,
                        String idempotencyKey) {
        if (idempotencyKey != null) {
            headers.set("Idempotency-Key", idempotencyKey);
        }
        headers.set(Correlation.HEADER, correlation());
        tokens.apply(headers, tenantId, customerId);
    }
}
