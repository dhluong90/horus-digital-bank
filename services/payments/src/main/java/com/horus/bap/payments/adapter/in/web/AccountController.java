package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.payments.application.port.in.AccountFactsUseCase;
import com.horus.bap.payments.domain.model.AccountFacts;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Account facts from the bank's core for payment validation (D-080). The tenant comes from the token. */
@RestController
@RequestMapping("/api/v1/accounts")
class AccountController {

    private final AccountFactsUseCase accounts;

    AccountController(AccountFactsUseCase accounts) {
        this.accounts = accounts;
    }

    record AccountFactsDto(String accountId, String partyId, String productCode, String currency, String status,
                           List<String> restrictions) {
        static AccountFactsDto of(AccountFacts f) {
            return new AccountFactsDto(f.accountId(), f.partyId(), f.productCode(), f.currency(), f.status(), f.restrictions());
        }
    }

    @GetMapping("/{accountId}/facts")
    @PreAuthorize("hasAuthority('SCOPE_svc:payments.read')")
    AccountFactsDto facts(@PathVariable String accountId) {
        return AccountFactsDto.of(accounts.facts(Caller.current().tenantId(), accountId));
    }
}
