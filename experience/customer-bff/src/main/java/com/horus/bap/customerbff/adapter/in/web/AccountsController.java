package com.horus.bap.customerbff.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.customerbff.adapter.in.web.Dtos.Account;
import com.horus.bap.customerbff.adapter.in.web.Dtos.AccountList;
import com.horus.bap.customerbff.adapter.in.web.Dtos.Home;
import com.horus.bap.customerbff.application.port.in.AccountsUseCase;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Home and accounts. The list comes from the customer relationships, the balances from payments, which reads the bank core (D-098). */
@RestController
@RequestMapping("/v1")
class AccountsController {

    private final AccountsUseCase accounts;

    AccountsController(AccountsUseCase accounts) {
        this.accounts = accounts;
    }

    @GetMapping("/home")
    @PreAuthorize("hasAuthority('SCOPE_accounts:read')")
    Home home(@AuthenticationPrincipal Jwt jwt) {
        return new Home(displayName(jwt), list());
    }

    @GetMapping("/accounts")
    @PreAuthorize("hasAuthority('SCOPE_accounts:read')")
    AccountList accounts() {
        return new AccountList(list(), false);
    }

    private List<Account> list() {
        return accounts.accounts(Caller.current().tenantId(), Caller.current().requireCustomer()).stream().map(Account::of).toList();
    }

    private static String displayName(Jwt jwt) {
        String name = jwt.getClaimAsString("name");
        if (name != null && !name.isBlank()) {
            return name;
        }
        String joined = ((jwt.getClaimAsString("given_name") == null ? "" : jwt.getClaimAsString("given_name")) + " "
                + (jwt.getClaimAsString("family_name") == null ? "" : jwt.getClaimAsString("family_name"))).trim();
        return joined.isEmpty() ? jwt.getClaimAsString("preferred_username") : joined;
    }
}
