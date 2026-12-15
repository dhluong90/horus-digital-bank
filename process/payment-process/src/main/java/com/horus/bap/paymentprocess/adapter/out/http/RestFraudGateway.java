package com.horus.bap.paymentprocess.adapter.out.http;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.adapter.out.http.HttpSupport.MoneyDto;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.FraudGateway;
import java.util.List;
import org.springframework.web.client.RestClient;

/** REST client for {@code POST /fraud/v1/payee-risk-assessments} of the fraud adapter (#304). The payee is an account of a bank. */
public class RestFraudGateway implements FraudGateway {

    private final RestClient http;
    private final ServiceTokenProvider tokens;

    public RestFraudGateway(RestClient.Builder builder, String fraudUrl, DownstreamProperties props, ServiceTokenProvider tokens) {
        this.http = HttpSupport.client(builder, fraudUrl, props);
        this.tokens = tokens;
    }

    private record PayeeDto(String scheme, String value, String bankCode) {
    }

    private record Body(String partyId, PayeeDto payee, MoneyDto amount) {
    }

    private record Reply(Integer score, Boolean muleListed, List<String> signals) {
    }

    @Override
    public Risk assess(String tenantId, String idempotencyKey, String partyId, String accountId, String bankCode, Money amount) {
        Reply reply = HttpSupport.call("fraud payee risk", () -> http.post().uri("/fraud/v1/payee-risk-assessments")
                .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, idempotencyKey))
                .body(new Body(partyId, new PayeeDto("ACCOUNT", accountId, bankCode == null || bankCode.isBlank() ? null : bankCode),
                        MoneyDto.of(amount)))
                .retrieve().body(Reply.class));
        if (reply == null || reply.score() == null) {
            throw new DownstreamUnavailableException("fraud payee risk answered without a score", null);
        }
        return new Risk(reply.score(), Boolean.TRUE.equals(reply.muleListed()), reply.signals() == null ? List.of() : reply.signals());
    }
}
