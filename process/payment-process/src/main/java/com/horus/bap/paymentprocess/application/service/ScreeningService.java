package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.in.ScreeningSteps;
import com.horus.bap.paymentprocess.application.port.out.AccountFactsGateway;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway;
import java.util.Set;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort.ScreeningDecision;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort.ScreeningDirection;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort.ScreeningRequest;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort.ScreeningStatus;

/** Asks the screening port about the creditor and hands its answer to the {@code pay-screening} rule set. */
public class ScreeningService implements ScreeningSteps {

    /** The answer for a credit to the payer's own account; the {@code pay-screening} rule SCR-OWN-ACCOUNT-EXEMPT reads it (D-110). */
    static final String EXEMPT_OWN_ACCOUNT = "EXEMPT_OWN_ACCOUNT";

    private final ScreeningPort screening;
    private final AccountFactsGateway accounts;
    private final CustomerGateway customers;
    private final Set<String> exemptProducts;

    public ScreeningService(ScreeningPort screening, AccountFactsGateway accounts, CustomerGateway customers, Set<String> exemptProducts) {
        this.screening = screening;
        this.accounts = accounts;
        this.customers = customers;
        this.exemptProducts = exemptProducts == null ? Set.of() : Set.copyOf(exemptProducts);
    }

    @Override
    public Answer screen(String tenantId, String paymentId, String debtorAccountId, String creditorAccountId, String creditorBankCode, String customerId, String creditorName, Money amount) {
        if (blank(creditorBankCode) && isPlainOwnTransfer(tenantId, customerId, debtorAccountId, creditorAccountId)) {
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
