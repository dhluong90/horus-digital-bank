package com.horus.bap.paymentprocess.adapter.out.http;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.adapter.out.http.HttpSupport.MoneyDto;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.FraudGateway;
import java.util.List;
import org.springframework.web.client.RestClient;

/** REST client for {@code POST /fraud/v1/payee-risk-assessments} of the fraud adapter (#304). The payee is an account, a PayNow proxy, a biller or an overseas beneficiary. */
public class RestFraudGateway implements FraudGateway {

    private final RestClient http;
    private final ServiceTokenProvider tokens;

    public RestFraudGateway(RestClient.Builder builder, String fraudUrl, DownstreamProperties props, ServiceTokenProvider tokens) {
        this.http = HttpSupport.client(builder, fraudUrl, props);
        this.tokens = tokens;
    }

    /** The value of a proxy is personal data, so the text of this record never prints it (it can reach a log through an error). */
    private record PayeeDto(String scheme, String value, String bankCode) {
        @Override
        public String toString() {
            return "PayeeDto[scheme=" + scheme + "]";
        }
    }

    private record Body(String partyId, PayeeDto payee, MoneyDto amount, @com.fasterxml.jackson.annotation.JsonInclude(
            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String countryCode) {
    }

    private record Reply(Integer score, Boolean muleListed, List<String> signals) {
    }

    @Override
    public Risk assess(String tenantId, String idempotencyKey, String partyId, String accountId, String bankCode, Money amount) {
        Reply reply = HttpSupport.call("fraud payee risk", () -> http.post().uri("/fraud/v1/payee-risk-assessments")
                .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, idempotencyKey))
                .body(new Body(partyId, new PayeeDto("ACCOUNT", accountId, bankCode == null || bankCode.isBlank() ? null : bankCode),
                        MoneyDto.of(amount), null))
                .retrieve().body(Reply.class));
        return risk(reply);
    }

    /** A payee that is no account of a bank: a PayNow proxy as given, or a biller by its code (#717). The value goes to the adapter only. */
    @Override
    public Risk assessPayee(String tenantId, String idempotencyKey, String partyId, String scheme, String value, String bankCode,
                            Money amount) {
        if (value.length() > 64) {
            throw new com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException(
                    "the payee is too long for the fraud assessment", null);
        }
        String v = value;
        Reply reply = HttpSupport.call("fraud payee risk", () -> http.post().uri("/fraud/v1/payee-risk-assessments")
                .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, idempotencyKey))
                .body(new Body(partyId, new PayeeDto(scheme, v, bankCode == null || bankCode.isBlank() ? null : bankCode),
                        MoneyDto.of(amount), null))
                .retrieve().body(Reply.class));
        return risk(reply);
    }

    /** The payee value is at most 64 characters, so a longer name is cut; the bank code is sent only when it is a BIC-sized code. */
    @Override
    public Risk assessOverseas(String tenantId, String idempotencyKey, String partyId, String beneficiaryName, String bankCode,
                               String countryCode, Money amount) {
        String value = beneficiaryName.length() > 64 ? beneficiaryName.substring(0, 64) : beneficiaryName;
        String bank = bankCode == null || bankCode.isBlank() || bankCode.length() > 11 ? null : bankCode;
        Reply reply = HttpSupport.call("fraud payee risk", () -> http.post().uri("/fraud/v1/payee-risk-assessments")
                .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, idempotencyKey))
                .body(new Body(partyId, new PayeeDto("OVERSEAS", value, bank), MoneyDto.of(amount), countryCode))
                .retrieve().body(Reply.class));
        return risk(reply);
    }

    private static Risk risk(Reply reply) {
        if (reply == null || reply.score() == null) {
            throw new DownstreamUnavailableException("fraud payee risk answered without a score", null);
        }
        return new Risk(reply.score(), Boolean.TRUE.equals(reply.muleListed()), reply.signals() == null ? List.of() : reply.signals());
    }
}
