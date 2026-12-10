package com.horus.bap.payments.adapter.out.acl;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.domain.model.AccountFacts;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/** {@code GET /core/v1/accounts/{accountId}} of {@code core-acl} (libs/adapter-sdk/api/core-acl.yaml). Balances are not read on. */
public class RestCoreAccounts implements CoreAccounts {

    private final RestClient client;
    private final ServiceTokenProvider tokens;

    public RestCoreAccounts(RestClient.Builder builder, String baseUrl, Duration connectTimeout, Duration readTimeout,
                            ServiceTokenProvider tokens) {
        this.client = AclClients.client(builder, baseUrl, connectTimeout, readTimeout);
        this.tokens = tokens;
    }

    record CoreAccountReply(String accountId, String customerId, String productCode, String currency, String status,
                            List<String> restrictions) {
    }

    @Override
    public Optional<AccountFacts> facts(String tenantId, String accountId) {
        try {
            CoreAccountReply a = client.get().uri("/core/v1/accounts/{accountId}", accountId)
                    .headers(h -> AclClients.headers(h, tokens, tenantId, null))
                    .retrieve().body(CoreAccountReply.class);
            if (a == null) {
                throw new CoreUnavailable("core-acl answered without an account", null);
            }
            return Optional.of(new AccountFacts(a.accountId(), a.customerId(), a.productCode(), a.currency(), a.status(),
                    a.restrictions()));
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            if (e.getStatusCode().is5xxServerError()) {
                throw new CoreUnavailable("core-acl answered " + e.getStatusCode().value(), e);
            }
            throw e;
        } catch (ResourceAccessException e) {
            throw new CoreUnavailable("core-acl did not answer", e);
        }
    }
}
