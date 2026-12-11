package com.horus.bap.paymentsbff.adapter.out.payments;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentsbff.adapter.out.UpstreamErrors;
import com.horus.bap.paymentsbff.application.port.out.PaymentsGateway;
import com.horus.bap.paymentsbff.domain.model.FastParticipant;
import com.horus.bap.paymentsbff.domain.model.ProxyLookup;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.ObjectMapper;

/** Calls the payments service (proxy-lookups, fast-participants) in resolve mode only. Its codes are mapped by {@link UpstreamErrors}; no retry. */
public class RestPaymentsGateway implements PaymentsGateway {

    private final RestClient client;
    private final ObjectMapper json;
    private final ServiceTokenProvider tokens;

    public RestPaymentsGateway(RestClient client, ObjectMapper json, ServiceTokenProvider tokens) {
        this.client = client;
        this.json = json;
        this.tokens = tokens;
    }

    record LookupCommand(String partyId, String method, String value, String qrPayload) {
    }

    record MoneyDto(String currency, long amountMinor) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record QrDto(String resolvedMethod, String merchantName, MoneyDto amount, String reference) {
    }

    /** bankCode and accountNumber are deliberately not read, so they can never reach the app. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record LookupDto(String lookupId, String partyId, String method, QrDto qr, String proxyType, String proxyValue, String payeeNameMasked,
                     boolean onUs, String status, Instant expiresAt, Instant createdAt, Instant confirmedAt) {
        ProxyLookup toDomain() {
            ProxyLookup.Qr q = qr == null ? null : new ProxyLookup.Qr(qr.resolvedMethod(), qr.merchantName(),
                    qr.amount() == null ? null : Money.ofMinor(qr.amount().currency(), qr.amount().amountMinor()), qr.reference());
            return new ProxyLookup(lookupId, method, proxyType, proxyValue, payeeNameMasked, onUs, status, q, expiresAt, createdAt, confirmedAt,
                    partyId);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ParticipantDto(String bankCode, String bankName, String bic, String accountFormatRegex, int minLength, int maxLength, boolean active) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ParticipantList(List<ParticipantDto> data) {
    }

    @Override
    public ProxyLookup createLookup(String tenantId, String partyId, String idempotencyKey, String method, String value, String qrPayload) {
        try {
            return client.post().uri("/api/v1/proxy-lookups").headers(h -> tokens.apply(h, tenantId, partyId))
                    .header("Idempotency-Key", idempotencyKey).body(new LookupCommand(partyId, method, value, qrPayload))
                    .retrieve().body(LookupDto.class).toDomain();
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @Override
    public Optional<ProxyLookup> findLookup(String tenantId, String partyId, String lookupId) {
        try {
            return Optional.of(client.get().uri("/api/v1/proxy-lookups/{id}", lookupId).headers(h -> tokens.apply(h, tenantId, partyId))
                    .retrieve().body(LookupDto.class).toDomain());
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @Override
    public ProxyLookup confirmLookup(String tenantId, String partyId, String idempotencyKey, String lookupId) {
        try {
            return client.post().uri("/api/v1/proxy-lookups/{id}:confirm", lookupId).headers(h -> tokens.apply(h, tenantId, partyId))
                    .header("Idempotency-Key", idempotencyKey).retrieve().body(LookupDto.class).toDomain();
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @Override
    public List<FastParticipant> listParticipants(String tenantId, String partyId, Boolean active) {
        try {
            ParticipantList list = client.get()
                    .uri(b -> b.path("/api/v1/fast-participants").queryParamIfPresent("active", Optional.ofNullable(active)).build())
                    .headers(h -> tokens.apply(h, tenantId, partyId)).retrieve().body(ParticipantList.class);
            return list.data().stream().map(p -> new FastParticipant(p.bankCode(), p.bankName(), p.bic(), p.accountFormatRegex(), p.minLength(),
                    p.maxLength(), p.active())).toList();
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record CreditorDto(String kind, String accountNumber, String bankCode) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record OrderDto(CreditorDto creditor) {
    }

    @Override
    public Optional<OrderCreditor> findOrderCreditor(String tenantId, String partyId, String paymentId) {
        try {
            OrderDto o = client.get().uri("/api/v2/payment-orders/{id}", paymentId).headers(h -> tokens.apply(h, tenantId, partyId))
                    .retrieve().body(OrderDto.class);
            CreditorDto c = o == null ? null : o.creditor();
            if (c == null || !"ACCOUNT".equals(c.kind()) || c.accountNumber() == null || c.accountNumber().isBlank()) {
                return Optional.empty();
            }
            return Optional.of(new OrderCreditor(c.accountNumber(), c.bankCode()));
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }
}
