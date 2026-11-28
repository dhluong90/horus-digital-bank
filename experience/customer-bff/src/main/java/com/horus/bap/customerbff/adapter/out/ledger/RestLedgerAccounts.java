package com.horus.bap.customerbff.adapter.out.ledger;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.customerbff.application.port.out.LedgerAccounts;
import com.horus.bap.customerbff.domain.model.AccountView;
import java.util.List;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/** Reads the customer's accounts with this service's token, naming the customer in a verified header (#48). */
public class RestLedgerAccounts implements LedgerAccounts {

    private final RestClient client;
    private final ServiceTokenProvider tokens;

    public RestLedgerAccounts(RestClient client, ServiceTokenProvider tokens) {
        this.client = client;
        this.tokens = tokens;
    }

    record MoneyDto(String currency, long amountMinor) {
        Money toMoney() {
            return Money.ofMinor(currency, amountMinor);
        }
    }

    record AccountDto(String accountId, String name, String maskedNumber, MoneyDto balance, MoneyDto availableBalance) {
    }

    record AccountList(List<AccountDto> data) {
    }

    @Override
    public List<AccountView> accountsOf(String tenantId, String customerId) {
        try {
            AccountList list = client.get().uri("/api/v1/accounts").headers(h -> tokens.apply(h, tenantId, customerId)).retrieve()
                    .body(AccountList.class);
            return list == null || list.data() == null ? List.of() : list.data().stream()
                    .map(a -> new AccountView(a.accountId(), a.name(), a.maskedNumber(), a.balance().toMoney(),
                            a.availableBalance().toMoney()))
                    .toList();
        } catch (ResourceAccessException e) {
            throw new LedgerUnavailableException("ledger did not answer", e);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().is5xxServerError()) {
                throw new LedgerUnavailableException("ledger answered " + e.getStatusCode().value(), e);
            }
            throw e;
        }
    }
}
