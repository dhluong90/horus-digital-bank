package com.horus.bap.customerbff.adapter.in.web;

import com.horus.bap.commons.money.Money;
import com.horus.bap.customerbff.domain.model.AccountView;
import java.util.List;

/** Wire shapes of the customer-bff API (api/openapi.yaml). Money is {currency, amountMinor}. */
final class Dtos {

    private Dtos() {
    }

    record MoneyDto(String currency, long amountMinor) {
        static MoneyDto of(Money m) {
            return new MoneyDto(m.currency().getCurrencyCode(), m.minorUnits());
        }
    }

    record SessionRequest(String username, String password) {
    }

    record Session(String displayName) {
    }

    record Account(String accountId, String name, String maskedNumber, MoneyDto balance, MoneyDto availableBalance) {
        static Account of(AccountView v) {
            return new Account(v.accountId(), v.name(), v.maskedNumber(), MoneyDto.of(v.balance()), MoneyDto.of(v.availableBalance()));
        }
    }

    record AccountList(List<Account> data, boolean hasNext) {
    }

    record Home(String displayName, List<Account> accounts) {
    }
}
