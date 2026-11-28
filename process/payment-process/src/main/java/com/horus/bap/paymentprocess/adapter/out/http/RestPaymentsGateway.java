package com.horus.bap.paymentprocess.adapter.out.http;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.paymentprocess.adapter.out.http.HttpSupport.MoneyDto;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.NewOrder;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.Order;
import org.springframework.web.client.RestClient;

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

    @Override
    public Order createOrder(String key, NewOrder o) {
        return post("/api/v1/payment-orders", key, new OrderBody(o.paymentId(), o.paymentType(), o.partyId(), o.debtorAccountId(),
                o.creditorAccountId(), MoneyDto.of(o.amount()), o.remittanceInformation(), o.endToEndId(), o.uetr()));
    }

    @Override
    public Order completeOrder(String key, String paymentId, String holdId, String journalId) {
        return post("/api/v1/payment-orders/" + paymentId + ":complete", key, new Complete(holdId, journalId));
    }

    @Override
    public Order rejectOrder(String key, String paymentId, String reasonCode, String reasonMessage) {
        return post("/api/v1/payment-orders/" + paymentId + ":reject", key, new Reject(reasonCode, reasonMessage));
    }

    private Order post(String path, String key, Object body) {
        OrderReply r = HttpSupport.call("payments", () -> client.post().uri(path)
                .headers(h -> {
                    h.set("Idempotency-Key", key);
                    h.set(Correlation.HEADER, HttpSupport.correlation());
                    tokens.bearer().ifPresent(h::setBearerAuth);
                })
                .body(body).retrieve().onStatus(s -> s.value() == 409, (rq, rs) -> {
                    throw new DownstreamUnavailableException("payments is busy with the same request", null);
                }).body(OrderReply.class));
        if (r == null) {
            throw new DownstreamUnavailableException("payments returned no body", null);
        }
        return r.toOrder();
    }
}
