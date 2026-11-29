package com.horus.bap.paymentprocess.adapter.out.http;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.adapter.out.http.HttpSupport.MoneyDto;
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

    record OrderBody(String paymentId, String paymentType, String partyId, String debtorAccountId, String creditorAccountId,
                     MoneyDto instructedAmount, String remittanceInformation, String endToEndId, String uetr) {
    }

    record Complete(String holdId, String journalId) {
    }

    record Reject(String reasonCode, String reasonMessage) {
    }

    record OrderReply(String paymentId, String status, MoneyDto projectedDailyTotal) {
        Order toOrder() {
            return new Order(paymentId, status, projectedDailyTotal == null ? null : projectedDailyTotal.toMoney());
        }
    }

    record ProxyLookupReply(String lookupId, String partyId, String proxyType, String proxyValue,
                            String bankCode, String accountNumber, String payeeNameMasked, boolean onUs, String status) {
        ProxyLookup toProxyLookup() {
            return new ProxyLookup(lookupId, partyId, proxyType, proxyValue, bankCode, accountNumber, payeeNameMasked, onUs, status);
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
    public Order createOrder(String tenantId, String key, NewOrder o) {
        return post("/api/v1/payment-orders", tenantId, key, new OrderBody(o.paymentId(), o.paymentType(), o.partyId(), o.debtorAccountId(),
                o.creditorAccountId(), MoneyDto.of(o.amount()), o.remittanceInformation(), o.endToEndId(), o.uetr()));
    }

    @Override
    public Order completeOrder(String tenantId, String key, String paymentId, String holdId, String journalId) {
        return post("/api/v1/payment-orders/" + paymentId + ":complete", tenantId, key, new Complete(holdId, journalId));
    }

    @Override
    public Order rejectOrder(String tenantId, String key, String paymentId, String reasonCode, String reasonMessage) {
        return post("/api/v1/payment-orders/" + paymentId + ":reject", tenantId, key, new Reject(reasonCode, reasonMessage));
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

    private Order post(String path, String tenantId, String key, Object body) {
        OrderReply r = HttpSupport.call("payments", () -> client.post().uri(path)
                .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, key))
                .body(body).retrieve().onStatus(s -> s.value() == 409, (rq, rs) -> {
                    throw new DownstreamUnavailableException("payments is busy with the same request", null);
                }).body(OrderReply.class));
        if (r == null) {
            throw new DownstreamUnavailableException("payments returned no body", null);
        }
        return r.toOrder();
    }
}
