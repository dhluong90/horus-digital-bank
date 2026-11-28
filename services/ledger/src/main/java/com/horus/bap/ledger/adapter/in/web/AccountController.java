package com.horus.bap.ledger.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.ledger.adapter.in.web.Dtos.AccountDto;
import com.horus.bap.ledger.adapter.in.web.Dtos.AccountFactsDto;
import com.horus.bap.ledger.adapter.in.web.Dtos.AccountList;
import com.horus.bap.ledger.adapter.in.web.Dtos.BalanceDto;
import com.horus.bap.ledger.adapter.in.web.Dtos.MoneyDto;
import com.horus.bap.ledger.application.port.in.AccountQuery;
import com.horus.bap.ledger.application.port.in.AccountQuery.AccountView;
import java.time.Clock;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/accounts")
class AccountController {

    private final AccountQuery accounts;
    private final Clock clock;

    AccountController(AccountQuery accounts, Clock clock) {
        this.accounts = accounts;
        this.clock = clock;
    }

    /** A customer has a handful of accounts, so one page holds all of them; the cursor fields keep the contract stable. */
    @GetMapping
    @PreAuthorize("hasAuthority('SCOPE_svc:ledger.read')")
    AccountList list() {
        Caller caller = Caller.current();
        var data = accounts.accountsOf(caller.tenantId(), caller.requireCustomer()).stream().map(AccountDto::of).toList();
        return new AccountList(data, null, false);
    }

    @GetMapping("/{accountId}/balance")
    @PreAuthorize("hasAuthority('SCOPE_svc:ledger.read')")
    BalanceDto balance(@PathVariable String accountId) {
        Caller caller = Caller.current();
        AccountView v = accounts.balanceOf(caller.tenantId(), caller.requireCustomer(), accountId);
        return new BalanceDto(accountId, MoneyDto.of(v.balance()), MoneyDto.of(v.availableBalance()), clock.instant());
    }

    @GetMapping("/{accountId}/facts")
    @PreAuthorize("hasAuthority('SCOPE_svc:ledger.read')")
    AccountFactsDto facts(@PathVariable String accountId) {
        Caller caller = Caller.current();
        return AccountFactsDto.of(accounts.factsOf(caller.tenantId(), accountId));
    }
}
