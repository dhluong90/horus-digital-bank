package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.ProblemBody;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.AccountBalancesUseCase;
import com.horus.bap.payments.application.port.in.AccountFactsUseCase;
import com.horus.bap.payments.application.port.in.OwnBankNameUseCase;
import com.horus.bap.payments.application.port.out.RegisteredNameReadAudit;
import com.horus.bap.payments.domain.model.AccountBalance;
import com.horus.bap.payments.domain.model.AccountFacts;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Account facts and balances from the bank's core (D-080, D-098). The tenant comes from the token. Only a name check is stored (#744). */
@RestController
@RequestMapping("/api/v1/accounts")
class AccountController {

    private static final int MAX_CUSTOMER_ID = 64;
    private static final int MAX_ACCOUNT_ID = 34;

    private final AccountFactsUseCase accounts;
    private final AccountBalancesUseCase balances;
    private final OwnBankNameUseCase names;
    private final RegisteredNameReadAudit nameReads;
    private final Clock clock;

    AccountController(AccountFactsUseCase accounts, AccountBalancesUseCase balances, OwnBankNameUseCase names,
                      RegisteredNameReadAudit nameReads, Clock clock) {
        this.nameReads = nameReads;
        this.clock = clock;
        this.accounts = accounts;
        this.balances = balances;
        this.names = names;
    }

    record AccountFactsDto(String accountId, String partyId, String productCode, String currency, String status,
                           List<String> restrictions) {
        static AccountFactsDto of(AccountFacts f) {
            return new AccountFactsDto(f.accountId(), f.partyId(), f.productCode(), f.currency(), f.status(), f.restrictions());
        }
    }

    record BalanceQueryDto(String customerId, List<String> accountIds) {
    }

    record MoneyDto(String currency, long amountMinor) {
    }

    record AccountBalanceDto(String accountId, String productCode, String currency, MoneyDto balance, MoneyDto available,
                             Instant asOf) {
        static AccountBalanceDto of(AccountBalance b) {
            return new AccountBalanceDto(b.accountId(), b.productCode(), b.currency(),
                    new MoneyDto(b.balance().currency().getCurrencyCode(), b.balance().minorUnits()),
                    new MoneyDto(b.available().currency().getCurrencyCode(), b.available().minorUnits()), b.asOf());
        }
    }

    record AccountBalanceListDto(List<AccountBalanceDto> data) {
    }

    @GetMapping("/{accountId}/facts")
    @PreAuthorize("hasAuthority('SCOPE_svc:payments.read')")
    AccountFactsDto facts(@PathVariable String accountId) {
        return AccountFactsDto.of(accounts.facts(Caller.current().tenantId(), accountId));
    }

    record HolderNameDto(String accountId, String holderName) {
        @Override
        public String toString() {
            return "HolderNameDto[accountId=" + accountId + "]";
        }
    }

    /**
     * The holder's name of a payable account at this bank (#370). The party is the customer the calling service acts for, never a
     * value from the request. The name is personal data: it is not logged, not cached and not put in an event.
     */
    @GetMapping("/{accountId}/holder-name")
    @PreAuthorize("hasAnyAuthority('SCOPE_svc:payments.read', 'SCOPE_svc:payments.customer.read')")
    ResponseEntity<HolderNameDto> holderName(@PathVariable String accountId) {
        if (accountId.isBlank() || accountId.length() > MAX_ACCOUNT_ID) {
            throw new com.horus.bap.payments.application.service.OwnBankNameUnavailable();
        }
        Caller caller = Caller.current();
        OwnBankNameUseCase.HolderName name = names.holderName(caller.tenantId(), caller.requireCustomer(), accountId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new HolderNameDto(name.accountId(), name.holderName()));
    }

    record RegisteredNameDto(String accountId, String registeredName) {
        @Override
        public String toString() {
            return "RegisteredNameDto[accountId=" + accountId + "]";
        }
    }

    /**
     * The holder's full name of an account at this bank, for the payment process (#744): service scope only, for the customer the calling
     * service acts for, never cached or logged, every read on the trail, answered or not.
     */
    @GetMapping("/{accountId}/registered-name")
    @PreAuthorize("hasAnyAuthority('SCOPE_svc:payments.read', 'SCOPE_svc:payments.write')")
    ResponseEntity<RegisteredNameDto> registeredName(@PathVariable String accountId,
                                                     @RequestParam(required = false) OwnBankNameUseCase.KnownAs knownAs) {
        if (accountId.isBlank() || accountId.length() > MAX_ACCOUNT_ID) {
            throw new com.horus.bap.payments.application.service.OwnBankNameUnavailable();
        }
        Caller caller = Caller.current();
        String party = caller.requireCustomer();
        boolean answered = false;
        try {
            OwnBankNameUseCase.RegisteredName name = names.registeredName(caller.tenantId(), party, accountId, knownAs);
            answered = true;
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(new RegisteredNameDto(name.accountId(), name.registeredName()));
        } finally {
            nameReads.recordOwnBank(caller.tenantId(), accountId.trim(), caller.subject(), party, knownAs == null ? null : knownAs.name(), answered, clock.instant());
        }
    }

    @PostMapping("/balances:query")
    @PreAuthorize("hasAuthority('SCOPE_svc:payments.balances.read')")
    AccountBalanceListDto balances(@RequestBody(required = false) BalanceQueryDto body) {
        validate(body);
        Caller caller = Caller.current();
        // Fail closed: the caller must act for a customer (X-Customer-Id on an on-behalf service token), and only for this one.
        if (!caller.requireCustomer().equals(body.customerId())) {
            throw new ProblemException(403, "CUSTOMER_MISMATCH", "Forbidden",
                    "customerId is not the customer the calling service acts for.");
        }
        return new AccountBalanceListDto(balances.balances(caller.tenantId(), body.customerId(), body.accountIds()).stream()
                .map(AccountBalanceDto::of).toList());
    }

    private static void validate(BalanceQueryDto body) {
        List<ProblemBody.Violation> v = new ArrayList<>();
        if (body == null || body.customerId() == null || body.customerId().isBlank() || body.customerId().length() > MAX_CUSTOMER_ID) {
            v.add(new ProblemBody.Violation("customerId", "INVALID", "is required, at most " + MAX_CUSTOMER_ID + " characters"));
        }
        List<String> ids = body == null ? null : body.accountIds();
        if (ids == null || ids.isEmpty() || ids.size() > AccountBalancesUseCase.MAX_ACCOUNTS) {
            v.add(new ProblemBody.Violation("accountIds", "INVALID", "1 to " + AccountBalancesUseCase.MAX_ACCOUNTS + " account ids"));
        } else if (ids.stream().anyMatch(id -> id == null || id.isBlank() || id.length() > MAX_ACCOUNT_ID)) {
            v.add(new ProblemBody.Violation("accountIds", "INVALID", "each id is 1 to " + MAX_ACCOUNT_ID + " characters"));
        } else if (new HashSet<>(ids).size() != ids.size()) {
            v.add(new ProblemBody.Violation("accountIds", "DUPLICATE", "each id appears once"));
        }
        if (!v.isEmpty()) {
            throw new ProblemException(422, "VALIDATION_FAILED", "Validation failed", "The request does not match the contract.", v);
        }
    }
}
