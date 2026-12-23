package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.in.ScreeningSteps;
import com.horus.bap.paymentprocess.application.port.out.AccountFactsGateway;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway;
import com.horus.bap.paymentprocess.application.port.out.ScreeningExemptionGateway;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort.ScreeningDecision;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort.ScreeningDirection;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort.ScreeningRequest;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort.ScreeningStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Asks the screening port about the creditor and hands its answer to the {@code pay-screening} rule set. */
public class ScreeningService implements ScreeningSteps {

    /** The answer for a credit to the payer's own account; the {@code pay-screening} rule SCR-OWN-ACCOUNT-EXEMPT reads it (D-110). */
    static final String EXEMPT_OWN_ACCOUNT = "EXEMPT_OWN_ACCOUNT";

    private static final String CLEAR = "CLEAR";
    private static final String POSSIBLE_HIT = "POSSIBLE_HIT";
    private static final String TRUE_HIT = "TRUE_HIT";

    /** How many times a failed overseas check is asked before the subject counts as not screened (technical resilience, not a business value). */
    static final int ATTEMPTS = 2;

    private final ScreeningPort screening;
    private final AccountFactsGateway accounts;
    private final CustomerGateway customers;
    private final ScreeningExemptionGateway audit;
    private final Set<String> exemptProducts;
    private final Set<String> exemptPaymentTypes;

    private final PaymentsGateway billers;
    private final java.time.Clock clock;

    public ScreeningService(ScreeningPort screening, AccountFactsGateway accounts, CustomerGateway customers, ScreeningExemptionGateway audit,
                            Set<String> exemptProducts, Set<String> exemptPaymentTypes) {
        this(screening, accounts, customers, audit, exemptProducts, exemptPaymentTypes, null);
    }

    public ScreeningService(ScreeningPort screening, AccountFactsGateway accounts, CustomerGateway customers, ScreeningExemptionGateway audit,
                            Set<String> exemptProducts, Set<String> exemptPaymentTypes, PaymentsGateway billers) {
        this(screening, accounts, customers, audit, exemptProducts, exemptPaymentTypes, billers, java.time.Clock.systemUTC());
    }

    public ScreeningService(ScreeningPort screening, AccountFactsGateway accounts, CustomerGateway customers, ScreeningExemptionGateway audit,
                            Set<String> exemptProducts, Set<String> exemptPaymentTypes, PaymentsGateway billers, java.time.Clock clock) {
        this.clock = clock;
        this.billers = billers;
        this.screening = screening;
        this.accounts = accounts;
        this.customers = customers;
        this.audit = audit;
        this.exemptProducts = exemptProducts == null ? Set.of() : Set.copyOf(exemptProducts);
        this.exemptPaymentTypes = exemptPaymentTypes == null ? Set.of() : Set.copyOf(exemptPaymentTypes);
    }

    @Override
    public Answer screen(String tenantId, String paymentId, String paymentType, String debtorAccountId, String creditorAccountId, String creditorBankCode, String customerId, String creditorName, Money amount) {
        // Only a payment type that credits nothing but creditorAccountId can be an own-account move; any other type is screened.
        if (paymentType != null && exemptPaymentTypes.contains(paymentType) && blank(creditorBankCode)
                && isPlainOwnTransfer(tenantId, customerId, debtorAccountId, creditorAccountId) && recorded(tenantId, paymentId, customerId,
                debtorAccountId, creditorAccountId)) {
            return new Answer(EXEMPT_OWN_ACCOUNT, "");
        }
        ScreeningDecision d;
        try {
            // The key is the payment, so a retry of the step asks the screening the same question and gets the same reference.
            d = screening.screen(tenantId, "screen:" + paymentId, new ScreeningRequest(customerId, ScreeningDirection.OUTBOUND,
                    creditorName == null ? "" : creditorName, null, null, amount));
        } catch (RuntimeException e) {
            return new Answer(ScreeningStatus.ERROR.name(), "");
        }
        if (d == null || d.status() == null) {
            return new Answer(ScreeningStatus.ERROR.name(), "");
        }
        return new Answer(d.status().name(), d.screeningRef() == null ? "" : d.screeningRef());
    }

    @Override
    public Answer screenBiller(String tenantId, String paymentId, String customerId, String billerCode, Money amount) {
        String name;
        try {
            name = billers == null || blank(billerCode) ? null : billers.biller(tenantId, billerCode.trim())
                    .filter(b -> "ACTIVE".equalsIgnoreCase(b.status())).map(PaymentsGateway.Biller::billerName).orElse(null);
        } catch (RuntimeException e) {
            name = null; // a lookup that fails is not a clear answer
        }
        if (blank(name)) {
            return new Answer(ScreeningStatus.ERROR.name(), ""); // nothing to screen is not a clear answer: fail closed
        }
        return ask(tenantId, "screen:" + paymentId, customerId, name.trim(), null, amount);
    }

    @Override
    public Answer screenProxy(String tenantId, String paymentId, String customerId, String proxyLookupId, Money amount) {
        java.util.Optional<PaymentsGateway.ProxyRegisteredName> found;
        try {
            found = billers == null || blank(proxyLookupId) ? java.util.Optional.empty() : billers.proxyRegisteredName(tenantId, proxyLookupId.trim());
        } catch (RuntimeException e) {
            return new Answer(ScreeningStatus.ERROR.name(), ""); // a lookup that fails is not a clear answer
        }
        if (found.isPresent() && !usable(found.get(), tenantId, customerId)) {
            // Someone else's, unconfirmed or stale lookup: its name proves nothing about this order's payee. Fail closed.
            return new Answer(ScreeningStatus.ERROR.name(), "");
        }
        String name = found.map(PaymentsGateway.ProxyRegisteredName::registeredName).orElse(null);
        if (blank(name)) {
            return new Answer(NAME_UNAVAILABLE, ""); // nothing to screen: fail closed with a reason of its own
        }
        return ask(tenantId, "screen:" + paymentId, customerId, name.trim(), null, amount);
    }

    /** The lookup is the order's own: same tenant, same customer, confirmed, and not past its expiry. Anything missing counts as not usable. */
    private boolean usable(PaymentsGateway.ProxyRegisteredName l, String tenantId, String customerId) {
        return !blank(tenantId) && tenantId.equals(l.tenantId())
                && !blank(customerId) && customerId.equals(l.partyId())
                && "CONFIRMED".equals(l.status())
                && l.expiresAt() != null && clock.instant().isBefore(l.expiresAt());
    }

    /**
     * Overseas (M6): the beneficiary and every identifier of the bank that is present (name, BIC, clearing code) are separate subjects,
     * each in the beneficiary's country, each with its own key so a retry of the step asks the same questions and gets the same
     * references. A check that fails is asked again (see {@link #ATTEMPTS}). Then: a TRUE_HIT on any subject stands; else, if any subject
     * could not be screened, the answer is NOT_SCREENED, even when another subject was a POSSIBLE_HIT (a review of the bank must not
     * release a payment whose beneficiary was never screened); else POSSIBLE_HIT; else CLEAR. Every reference is kept.
     */
    @Override
    public Answer screenOverseas(String tenantId, String paymentId, String customerId, String creditorName, Map<String, String> bankIdentifiers,
                                 String creditorCountry, Money amount) {
        if (blank(creditorName) || blank(creditorCountry)) {
            return new Answer(ScreeningStatus.ERROR.name(), ""); // nothing to screen is not a clear answer: fail closed
        }
        List<Answer> answers = new ArrayList<>();
        answers.add(askWithRetry(tenantId, "screen:" + paymentId, customerId, creditorName, creditorCountry, amount));
        if (bankIdentifiers != null) {
            new TreeMap<>(bankIdentifiers).forEach((field, value) -> {
                if (!blank(value)) {
                    answers.add(askWithRetry(tenantId, "screen:" + paymentId + ":bank:" + field, customerId, value, creditorCountry, amount));
                }
            });
        }
        List<String> refs = answers.stream().map(Answer::screeningRef).filter(r -> !r.isEmpty()).toList();
        Answer decisive = answers.stream().filter(a -> TRUE_HIT.equals(a.status())).findFirst().orElse(null);
        if (decisive == null && answers.stream().anyMatch(a -> !isAnswer(a.status()))) {
            return new Answer(NOT_SCREENED, "", refs);
        }
        if (decisive == null) {
            decisive = answers.stream().filter(a -> POSSIBLE_HIT.equals(a.status())).findFirst().orElse(answers.get(0));
        }
        return new Answer(decisive.status(), decisive.screeningRef(), refs);
    }

    private Answer askWithRetry(String tenantId, String key, String customerId, String name, String country, Money amount) {
        Answer a = ask(tenantId, key, customerId, name, country, amount);
        for (int i = 1; i < ATTEMPTS && !isAnswer(a.status()); i++) {
            a = ask(tenantId, key, customerId, name, country, amount);
        }
        return a;
    }

    private Answer ask(String tenantId, String key, String customerId, String name, String country, Money amount) {
        ScreeningDecision d;
        try {
            d = screening.screen(tenantId, key, new ScreeningRequest(customerId, ScreeningDirection.OUTBOUND, name, country, null, amount));
        } catch (RuntimeException e) {
            return new Answer(ScreeningStatus.ERROR.name(), "");
        }
        if (d == null || d.status() == null) {
            return new Answer(ScreeningStatus.ERROR.name(), "");
        }
        return new Answer(d.status().name(), d.screeningRef() == null ? "" : d.screeningRef());
    }

    /** True when the screening gave a real answer about the subject. */
    private static boolean isAnswer(String status) {
        return CLEAR.equals(status) || POSSIBLE_HIT.equals(status) || TRUE_HIT.equals(status);
    }

    private boolean recorded(String tenantId, String paymentId, String customerId, String debtorAccountId, String creditorAccountId) {
        try {
            audit.record(tenantId, "screening-exempt:" + paymentId, paymentId, customerId, debtorAccountId, creditorAccountId);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * True only when everything D-110 asks is proven: both accounts are the customer's alone (payments names the customer as party,
     * the customer record shows an OWNER with a SINGLE mandate), both are active, unrestricted and of a listed personal product, and
     * the customer is active and unrestricted. Not provable today: trust or POA flags beyond the product list, and PEP or sanctions
     * marks beyond {@code restricted}. Any doubt or failed lookup means screen.
     */
    private boolean isPlainOwnTransfer(String tenantId, String customerId, String debtorAccountId, String creditorAccountId) {
        // Cheapest first: what the call already carries, then the two account reads, then the customer reads. Each step that fails ends
        // the check, so a refused payment costs as few downstream calls as possible.
        if (blank(customerId) || blank(debtorAccountId) || blank(creditorAccountId) || exemptProducts.isEmpty()
                || debtorAccountId.equals(creditorAccountId)) {
            return false;
        }
        try {
            if (!plainAccount(tenantId, customerId, debtorAccountId) || !plainAccount(tenantId, customerId, creditorAccountId)) {
                return false;
            }
            var party = customers.partyFacts(tenantId, customerId);
            if (party.isEmpty() || !"ACTIVE".equals(party.get().status()) || party.get().restricted()) {
                return false;
            }
            return soleOwner(tenantId, customerId, debtorAccountId) && soleOwner(tenantId, customerId, creditorAccountId);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** The account is the customer's, active, unrestricted and of a listed personal product (one read of payments). */
    private boolean plainAccount(String tenantId, String customerId, String accountId) {
        var facts = accounts.accountFacts(tenantId, accountId);
        if (facts.isEmpty()) {
            return false;
        }
        var f = facts.get();
        return customerId.equals(f.partyId()) && "ACTIVE".equals(f.status())
                && (f.restrictions() == null || f.restrictions().isEmpty()) && exemptProducts.contains(f.productCode());
    }

    /** The customer record shows the customer as the OWNER with a SINGLE mandate on the account. */
    private boolean soleOwner(String tenantId, String customerId, String accountId) {
        var rel = customers.accountRelationship(tenantId, customerId, accountId);
        return rel != null && rel.linked() && "OWNER".equals(rel.relationshipType()) && "SINGLE".equals(rel.mandateType());
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
