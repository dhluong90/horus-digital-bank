package com.horus.bap.paymentprocess.adapter.out.http;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.paymentprocess.adapter.out.http.HttpSupport.MoneyDto;
import com.horus.bap.paymentprocess.adapter.out.http.HttpSupport.Problem;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.LedgerGateway;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

public class RestLedgerGateway implements LedgerGateway {

    private final RestClient client;
    private final ServiceTokenProvider tokens;

    public RestLedgerGateway(RestClient.Builder builder, DownstreamProperties props, ServiceTokenProvider tokens) {
        this.client = HttpSupport.client(builder, props.ledgerUrl(), props);
        this.tokens = tokens;
    }

    record HoldBody(String paymentId, String accountId, MoneyDto amount) {
    }

    record HoldReply(String holdId) {
    }

    record CaptureBody(String creditAccountId) {
    }

    record JournalReply(String journalId) {
    }

    @Override
    public HoldResult placeHold(String key, String paymentId, String accountId, Money amount) {
        try {
            HoldReply r = HttpSupport.call("ledger", () -> client.post().uri("/api/v1/holds").headers(h -> headers(h, key))
                    .body(new HoldBody(paymentId, accountId, MoneyDto.of(amount))).retrieve().body(HoldReply.class));
            return new HoldResult.Held(r.holdId());
        } catch (DownstreamUnavailableException e) {
            if (e.getCause() instanceof RestClientResponseException re && re.getStatusCode().value() == 503) {
                Problem p = re.getResponseBodyAs(Problem.class);
                if (p != null && "CORE_UNAVAILABLE".equals(p.code())) {
                    return new HoldResult.Refused("CORE_UNAVAILABLE", "The bank core is not available. Nothing was changed.");
                }
            }
            throw e;
        } catch (RestClientResponseException e) {
            Problem p = e.getResponseBodyAs(Problem.class);
            if (e.getStatusCode().value() == 409 && p != null && "IDEMPOTENCY_IN_FLIGHT".equals(p.code())) {
                throw new DownstreamUnavailableException("ledger is busy with the same request", e);
            }
            if (e.getStatusCode().value() == 422 || e.getStatusCode().value() == 404) {
                return new HoldResult.Refused(p == null || p.code() == null ? "HOLD_REFUSED" : p.code(),
                        p == null || p.detail() == null ? "The ledger refused the hold." : p.detail());
            }
            throw e;
        }
    }

    @Override
    public String capture(String key, String holdId, String creditAccountId) {
        try {
            JournalReply r = HttpSupport.call("ledger", () -> client.post().uri("/api/v1/holds/" + holdId + ":capture")
                    .headers(h -> headers(h, key)).body(new CaptureBody(creditAccountId)).retrieve().body(JournalReply.class));
            return r.journalId();
        } catch (RestClientResponseException e) {
            Problem p = e.getResponseBodyAs(Problem.class);
            if (e.getStatusCode().value() == 409 && p != null && "IDEMPOTENCY_IN_FLIGHT".equals(p.code())) {
                throw new DownstreamUnavailableException("ledger is busy with the same request", e);
            }
            throw e;
        }
    }

    private void headers(org.springframework.http.HttpHeaders h, String key) {
        h.set("Idempotency-Key", key);
        h.set(Correlation.HEADER, HttpSupport.correlation());
        tokens.bearer().ifPresent(h::setBearerAuth);
    }
}
