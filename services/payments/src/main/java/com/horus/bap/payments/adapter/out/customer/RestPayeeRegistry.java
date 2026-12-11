package com.horus.bap.payments.adapter.out.customer;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.application.port.out.PayeeRegistry;
import java.time.Duration;
import java.util.Optional;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * The customer service over HTTP: {@code GET /api/v1/payees/{id}/facts} and {@code POST /api/v1/parties/{party}/payees/{id}/first-payment}
 * (scopes svc:customer.read and svc:customer.payee.first-payment). Anything but a clear answer is {@link Unavailable}; the caller then treats the
 * payment as a first payment.
 */
public class RestPayeeRegistry implements PayeeRegistry {

    private final RestClient client;
    private final ServiceTokenProvider tokens;

    public RestPayeeRegistry(RestClient.Builder builder, String baseUrl, Duration connectTimeout, Duration readTimeout, ServiceTokenProvider tokens) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeout);
        factory.setReadTimeout(readTimeout);
        this.client = builder.baseUrl(baseUrl).requestFactory(factory).build();
        this.tokens = tokens;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Facts(String payeeId, String partyId, String accountId, String bankCode, String proxyType, String proxyValue, Boolean newPayee) {
    }

    @Override
    public Optional<PayeeRecord> find(String tenantId, String partyId, String payeeId) {
        try {
            Facts f = client.get().uri("/api/v1/payees/{id}/facts", payeeId).headers(h -> tokens.apply(h, tenantId, partyId))
                    .retrieve().body(Facts.class);
            if (f == null) {
                throw new Unavailable("customer answered no payee body", null);
            }
            // A record without the flag is read as new: only an explicit false lowers the step-up.
            return Optional.of(new PayeeRecord(f.payeeId(), f.partyId(), f.accountId(), f.bankCode(), f.proxyType(), f.proxyValue(),
                    !Boolean.FALSE.equals(f.newPayee())));
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            throw new Unavailable("customer answered " + e.getStatusCode().value(), e);
        } catch (RestClientException e) {
            throw new Unavailable("customer not reachable", e);
        }
    }

    @Override
    public void recordFirstPayment(String tenantId, String partyId, String payeeId, String idempotencyKey) {
        try {
            client.post().uri("/api/v1/parties/{party}/payees/{id}/first-payment", partyId, payeeId)
                    .headers(h -> tokens.apply(h, tenantId, partyId)).header("Idempotency-Key", idempotencyKey)
                    .retrieve().toBodilessEntity();
        } catch (RestClientException e) {
            throw new Unavailable("customer did not record the first payment", e);
        }
    }
}
