package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.in.ScreeningSteps;
import com.horus.bap.paymentprocess.application.port.out.AccountFactsGateway;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway;
import com.horus.bap.paymentprocess.application.port.out.ScreeningExemptionGateway;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort.ScreeningDecision;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort.ScreeningDirection;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort.ScreeningRequest;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort.ScreeningStatus;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** Asks the screening port about the creditor and hands its answer to the {@code pay-screening} rule set. */
public class ScreeningService implements ScreeningSteps {

    /** The answer for a credit to the payer's own account; the {@code pay-screening} rule SCR-OWN-ACCOUNT-EXEMPT reads it (D-110). */
    static final String EXEMPT_OWN_ACCOUNT = "EXEMPT_OWN_ACCOUNT";

    /** The rule of {@code pay-screening} that lets an exempt payment through; written to the audit record. */
    static final String EXEMPTION_RULE_ID = "SCR-OWN-ACCOUNT-EXEMPT";

    private final ScreeningPort screening;
    private final AccountFactsGateway accounts;
    private final CustomerGateway customers;
    private final ScreeningExemptionGateway audit;
    private final Set<String> exemptProducts;
    private final Set<String> exemptPaymentTypes;

    public ScreeningService(ScreeningPort screening, AccountFactsGateway accounts, CustomerGateway customers, ScreeningExemptionGateway audit,
                            Set<String> exemptProducts, Set<String> exemptPaymentTypes) {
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

    /**
     * D-110 condition 8: the exemption stands only once payments has written its immutable audit record. The call is idempotent per
     * payment, so a step retry is safe. If it fails, the payment is screened (fail closed).
     */
    @Override
    public Answer screenOverseas(String tenantId, String paymentId, String customerId, String creditorName, String creditorBank,
                                 String creditorCountry, Money amount) {
        if (blank(creditorName) || blank(creditorCountry)) {
            return new Answer(ScreeningStatus.ERROR.name(), ""); // nothing to screen is not a clear answer: fail closed
        }
        // One check for the beneficiary and, when the customer named one, one for the bank, each in the beneficiary's country. Each has
        // its own key, so a retry of the step asks the same questions and gets the same references.
        Answer worst = ask(tenantId, "screen:" + paymentId, customerId, creditorName, creditorCountry, amount);
        if (!blank(creditorBank)) {
            Answer bank = ask(tenantId, "screen:" + paymentId + ":bank", customerId, creditorBank, creditorCountry, amount);
            if (severity(bank.status()) > severity(worst.status())) {
                worst = bank;
            }
        }
        return worst;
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

    private static int severity(String status) {
        return switch (status) {
            case "TRUE_HIT" -> 3;
            case "POSSIBLE_HIT" -> 2;
            case "CLEAR" -> 0;
            default -> 1;
        };
    }

    private boolean recorded(String tenantId, String paymentId, String customerId, String debtorAccountId, String creditorAccountId) {
        try {
            audit.record(tenantId, "screening-exempt:" + paymentId, paymentId, customerId, debtorAccountId, creditorAccountId,
                    EXEMPTION_RULE_ID, List.copyOf(new TreeSet<>(exemptProducts)));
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
        if (blank(customerId) || blank(debtorAccountId) || blank(creditorAccountId) || exemptProducts.isEmpty()) {
            return false;
        }
        try {
            var party = customers.partyFacts(tenantId, customerId);
            if (party.isEmpty() || !"ACTIVE".equals(party.get().status()) || party.get().restricted()) {
                return false;
            }
            return soleOwned(tenantId, customerId, debtorAccountId) && soleOwned(tenantId, customerId, creditorAccountId);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private boolean soleOwned(String tenantId, String customerId, String accountId) {
        var facts = accounts.accountFacts(tenantId, accountId);
        if (facts.isEmpty()) {
            return false;
        }
        var f = facts.get();
        boolean plain = customerId.equals(f.partyId()) && "ACTIVE".equals(f.status())
                && (f.restrictions() == null || f.restrictions().isEmpty()) && exemptProducts.contains(f.productCode());
        if (!plain) {
            return false;
        }
        var rel = customers.accountRelationship(tenantId, customerId, accountId);
        return rel != null && rel.linked() && "OWNER".equals(rel.relationshipType()) && "SINGLE".equals(rel.mandateType());
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
