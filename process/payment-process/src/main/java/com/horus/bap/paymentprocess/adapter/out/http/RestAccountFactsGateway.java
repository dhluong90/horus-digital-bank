package com.horus.bap.paymentprocess.adapter.out.http;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.application.port.out.AccountFactsGateway;
import java.util.List;
import java.util.Optional;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

/**
 * Reads account facts over HTTP. Until an account read exists behind {@code core-acl} (D-080), the facts come from
 * {@code GET /api/v1/accounts/{accountId}/facts} at {@code payment-process.downstream.ledger-url}; this adapter makes no write call.
 */
public class RestAccountFactsGateway implements AccountFactsGateway {

    private final RestClient client;
    private final ServiceTokenProvider tokens;

    public RestAccountFactsGateway(RestClient.Builder builder, DownstreamProperties props, ServiceTokenProvider tokens) {
        this.client = HttpSupport.client(builder, props.ledgerUrl(), props);
        this.tokens = tokens;
    }

    record AccountFactsReply(String accountId, String partyId, String currency, String status,
                             String productCode, List<String> restrictions) {
    }

    @Override
    public Optional<AccountFacts> accountFacts(String tenantId, String accountId) {
        try {
            AccountFactsReply r = HttpSupport.call("ledger", () -> client.get()
                    .uri("/api/v1/accounts/{accountId}/facts", accountId)
                    .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, null))
                    .retrieve()
                    .body(AccountFactsReply.class));
            if (r == null) {
                return Optional.empty();
            }
            List<String> restrictions = r.restrictions() == null ? List.of() : List.copyOf(r.restrictions());
            return Optional.of(new AccountFacts(
                    r.accountId(), r.partyId(), r.currency(), r.status(), r.productCode(), restrictions));
        } catch (HttpClientErrorException.NotFound e) {
            return Optional.empty();
        }
    }
}
