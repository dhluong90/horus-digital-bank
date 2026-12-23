package com.horus.bap.payments.adapter.out.acl;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.domain.model.AccountBalance;
import com.horus.bap.payments.domain.model.AccountFacts;
import com.horus.bap.payments.domain.model.AccountHolder;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * {@code GET /core/v1/accounts/{accountId}} of {@code core-acl} (libs/adapter-sdk/api/core-acl.yaml). The facts read passes
 * no balance on; the balances query (D-098) passes the core's balance on and stores nothing.
 */
public class RestCoreAccounts implements CoreAccounts {

    /** The core-acl restriction that only reports a lien (libs/adapter-sdk/api/core-acl.yaml, CoreAccount.restrictions). */
    static final String INFORMATIONAL_RESTRICTION = "LIEN_PRESENT";

    private final RestClient client;
    private final ServiceTokenProvider tokens;
    private final Clock clock;

    public RestCoreAccounts(RestClient.Builder builder, String baseUrl, Duration connectTimeout, Duration readTimeout,
                            ServiceTokenProvider tokens, Clock clock) {
        this.client = AclClients.client(builder, baseUrl, connectTimeout, readTimeout);
        this.tokens = tokens;
        this.clock = clock;
    }

    record MoneyReply(String currency, Long amountMinor) {
        Money toMoney() {
            if (currency == null || amountMinor == null) {
                throw new CoreUnavailable("core-acl answered an account without a balance", null);
            }
            return Money.ofMinor(currency, amountMinor);
        }
    }

    record CoreAccountReply(String accountId, String customerId, String productCode, String currency, String status,
                            List<String> restrictions, MoneyReply balance, MoneyReply availableBalance,
                            String holderName) {
    }

    @Override
    public Optional<AccountBalance> balance(String tenantId, String accountId) {
        return read(tenantId, accountId).map(a -> {
            if (a.balance() == null || a.availableBalance() == null) {
                throw new CoreUnavailable("core-acl answered an account without a balance", null);
            }
            return new AccountBalance(a.accountId(), a.customerId(), a.productCode(), a.currency(), a.balance().toMoney(),
                    a.availableBalance().toMoney(), clock.instant());
        });
    }

    @Override
    public Optional<AccountFacts> facts(String tenantId, String accountId) {
        return read(tenantId, accountId).map(a -> new AccountFacts(a.accountId(), a.customerId(), a.productCode(), a.currency(),
                a.status(), blocking(a.restrictions())));
    }

    /**
     * core-acl sets LIEN_PRESENT while a lien (Money Lock) locks funds. It is a note for internal callers, not a block: the account
     * still pays what is not locked, and the core and the hub already refuse any amount that needs locked money. Left in, it made
     * every payment from a locked account read as "account restricted". Any other restriction, known or not, is kept, so this fails closed.
     */
    private static List<String> blocking(List<String> restrictions) {
        return restrictions == null ? List.of() : restrictions.stream().filter(r -> !INFORMATIONAL_RESTRICTION.equals(r)).toList();
    }

    @Override
    public Optional<AccountHolder> holder(String tenantId, String accountId) {
        return read(tenantId, accountId).map(a -> new AccountHolder(a.accountId(), a.holderName(), a.status(), a.restrictions()));
    }

    private Optional<CoreAccountReply> read(String tenantId, String accountId) {
        try {
            CoreAccountReply a = client.get().uri("/core/v1/accounts/{accountId}", accountId)
                    .headers(h -> AclClients.headers(h, tokens, tenantId, null))
                    .retrieve().body(CoreAccountReply.class);
            if (a == null) {
                throw new CoreUnavailable("core-acl answered without an account", null);
            }
            return Optional.of(a);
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
