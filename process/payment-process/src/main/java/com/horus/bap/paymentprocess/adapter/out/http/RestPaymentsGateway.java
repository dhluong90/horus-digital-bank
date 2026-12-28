package com.horus.bap.paymentprocess.adapter.out.http;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.adapter.out.http.HttpSupport.Problem;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

public class RestPaymentsGateway implements PaymentsGateway {

    private final RestClient client;
    private final ServiceTokenProvider tokens;

    public RestPaymentsGateway(RestClient.Builder builder, DownstreamProperties props, ServiceTokenProvider tokens) {
        this.client = HttpSupport.client(builder, props.paymentsUrl(), props);
        this.tokens = tokens;
    }

    /** The fields of the {@code :confirm} reply this service reads; the destination is never read from it (#292). */
    record ProxyLookupReply(String lookupId, String partyId, String payeeNameMasked, String status) {
        ProxyLookup toProxyLookup() {
            return new ProxyLookup(lookupId, partyId, payeeNameMasked, status);
        }
    }

    record FastParticipantReply(String bankCode, String bankName, String bic, String accountFormatRegex,
                                int minLength, int maxLength, boolean active) {
        FastParticipant toFastParticipant() {
            return new FastParticipant(bankCode, bankName, bic, accountFormatRegex, minLength, maxLength, active);
        }
    }

    record BillerReply(String billerCode, String billerName, String settlementMode, String settlementAccountId,
                       String settlementBankCode, String referenceRegex, String status) {
        Biller toBiller() {
            return new Biller(billerCode, billerName, settlementMode, settlementAccountId, settlementBankCode, referenceRegex, status);
        }
    }

    @Override
    public ProxyConfirmResult confirmProxyLookup(String tenantId, String key, String lookupId, String paymentId) {
        try {
            ProxyLookupReply r = HttpSupport.call("payments", () -> client.post()
                    .uri("/api/v1/proxy-lookups/{lookupId}:confirm", lookupId)
                    .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, key))
                    .retrieve()
                    .body(ProxyLookupReply.class));
            if (r == null) {
                throw new DownstreamUnavailableException("payments returned no body", null);
            }
            return new ProxyConfirmResult.Confirmed(r.toProxyLookup());
        } catch (RestClientResponseException e) {
            Problem p = readProblem(e);
            int status = e.getStatusCode().value();
            if (status == 409 && p != null && "IDEMPOTENCY_IN_FLIGHT".equals(p.code())) {
                throw new DownstreamUnavailableException("payments is busy with the same request", e);
            }
            if (status == 404 || status == 409 || status == 422) {
                String fallback = status == 404 ? "PROXY_LOOKUP_NOT_FOUND" : "PROXY_LOOKUP_FAILED";
                String code = p != null && p.code() != null && !p.code().isBlank() ? p.code() : fallback;
                String detail = p != null && p.detail() != null ? p.detail() : "Proxy lookup confirmation was refused.";
                return new ProxyConfirmResult.Refused(code, detail);
            }
            throw e;
        }
    }

    @Override
    public Optional<FastParticipant> fastParticipant(String tenantId, String bankCode) {
        return getOptional(() -> client.get()
                .uri("/api/v1/fast-participants/{bankCode}", bankCode)
                .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, null))
                .retrieve()
                .body(FastParticipantReply.class)).map(FastParticipantReply::toFastParticipant);
    }

    @Override
    public Optional<Biller> biller(String tenantId, String billerCode) {
        return getOptional(() -> client.get()
                .uri("/api/v1/billers/{billerCode}", billerCode)
                .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, null))
                .retrieve()
                .body(BillerReply.class)).map(BillerReply::toBiller);
    }

    record RegisteredNameReply(String lookupId, String tenantId, String partyId, String status, java.time.Instant expiresAt,
                               String registeredName) {
        @Override
        public String toString() {
            return "RegisteredNameReply[lookupId=" + lookupId + "]";
        }
    }

    record PayeeReply(String lookupId, String tenantId, String partyId, String status, String scheme, String value, String bankCode) {
        @Override
        public String toString() {
            return "PayeeReply[lookupId=" + lookupId + "]";
        }
    }

    @Override
    public Optional<ProxyPayee> proxyPayee(String tenantId, String lookupId) {
        return getOptional(() -> client.get()
                .uri("/api/v1/proxy-lookups/{lookupId}/payee", lookupId)
                .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, null))
                .retrieve()
                .body(PayeeReply.class))
                .map(r -> new ProxyPayee(r.lookupId(), r.tenantId(), r.partyId(), r.status(), r.scheme(), r.value(), r.bankCode()));
    }

    @Override
    public Optional<ProxyRegisteredName> proxyRegisteredName(String tenantId, String lookupId) {
        return getOptional(() -> client.get()
                .uri("/api/v1/proxy-lookups/{lookupId}/registered-name", lookupId)
                .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, null))
                .retrieve()
                .body(RegisteredNameReply.class))
                .map(r -> new ProxyRegisteredName(r.lookupId(), r.tenantId(), r.partyId(), r.status(), r.expiresAt(),
                        r.registeredName() == null ? null : r.registeredName().trim()));
    }

    record OwnBankNameReply(String accountId, String registeredName) {
        @Override
        public String toString() {
            return "OwnBankNameReply[accountId=" + accountId + "]";
        }
    }

    @Override
    public OwnBankName ownBankName(String tenantId, String customerId, String accountId, KnownAs knownAs) {
        try {
            OwnBankNameReply r = HttpSupport.call("payments", () -> client.get()
                    .uri(b -> b.path("/api/v1/accounts/{accountId}/registered-name")
                            .queryParamIfPresent("knownAs", Optional.ofNullable(knownAs)).build(accountId))
                    .headers(h -> HttpSupport.headers(h, tokens, tenantId, customerId, null))
                    .retrieve()
                    .body(OwnBankNameReply.class));
            return new OwnBankName(r == null ? null : r.registeredName(), null);
        } catch (RestClientResponseException e) {
            Problem p = HttpSupport.is(e, 422) ? readProblem(e) : null;
            if (p == null || p.code() == null) {
                throw new DownstreamUnavailableException("payments answered " + e.getStatusCode().value() + " for a name", e);
            }
            return new OwnBankName(null, p.code());
        }
    }

    record NameCheckReply(java.time.Instant expiresAt, Boolean renewable) {
    }

    @Override
    public Optional<NameCheck> nameCheck(String tenantId, String lookupId) {
        return getOptional(() -> client.get()
                .uri("/api/v1/proxy-lookups/{lookupId}", lookupId)
                .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, null))
                .retrieve()
                .body(NameCheckReply.class)).map(r -> new NameCheck(r.expiresAt(), r.renewable()));
    }

    private <T> Optional<T> getOptional(Supplier<T> call) {
        try {
            return Optional.ofNullable(HttpSupport.call("payments", call));
        } catch (HttpClientErrorException.NotFound e) {
            return Optional.empty();
        }
    }

    private static Problem readProblem(RestClientResponseException e) {
        try {
            return e.getResponseBodyAs(Problem.class);
        } catch (RuntimeException ignored) {
            return null;
        }
    }
}
