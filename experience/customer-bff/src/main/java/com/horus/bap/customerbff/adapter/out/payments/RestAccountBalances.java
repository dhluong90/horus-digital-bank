package com.horus.bap.customerbff.adapter.out.payments;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.customerbff.application.port.out.AccountBalances;
import com.horus.bap.customerbff.application.port.out.AccountsUnavailableException;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/** {@code POST /api/v1/accounts/balances:query} of {@code payments} (D-098), with this service's token, never the customer's (#48). */
public class RestAccountBalances implements AccountBalances {

    /** {@code BalanceQuery.accountIds.maxItems} of the payments contract. */
    static final int MAX_PER_CALL = 50;

    private final RestClient client;
    private final ServiceTokenProvider tokens;

    public RestAccountBalances(RestClient client, ServiceTokenProvider tokens) {
        this.client = client;
        this.tokens = tokens;
    }

    record Query(String customerId, List<String> accountIds) {
    }

    record MoneyDto(String currency, long amountMinor) {
        Money toMoney() {
            return Money.ofMinor(currency, amountMinor);
        }
    }

    record BalanceDto(String accountId, String productCode, String currency, MoneyDto balance, MoneyDto available) {
    }

    record BalanceList(List<BalanceDto> data) {
    }

    @Override
    public int maxPerCall() {
        return MAX_PER_CALL;
    }

    @Override
    public List<Balance> balancesOf(String tenantId, String customerId, List<String> accountIds) {
        if (accountIds.isEmpty()) {
            return List.of();
        }
        try {
            BalanceList list = client.post().uri("/api/v1/accounts/balances:query").contentType(MediaType.APPLICATION_JSON)
                    .headers(h -> tokens.apply(h, tenantId, customerId)).body(new Query(customerId, accountIds))
                    .retrieve().body(BalanceList.class);
            return list == null || list.data() == null ? List.of() : list.data().stream()
                    .map(b -> new Balance(b.accountId(), b.productCode(), b.balance().toMoney(), b.available().toMoney()))
                    .toList();
        } catch (ResourceAccessException e) {
            throw new AccountsUnavailableException("payments did not answer", e);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().is5xxServerError()) {
                throw new AccountsUnavailableException("payments answered " + e.getStatusCode().value(), e);
            }
            throw e;
        }
    }
}
