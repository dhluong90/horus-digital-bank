package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.paymentprocess.application.port.in.RailOnUsSteps;
import com.horus.bap.paymentprocess.application.port.out.LedgerGateway;
import com.horus.bap.paymentprocess.application.port.out.LedgerGateway.AccountFacts;
import com.horus.bap.paymentprocess.domain.model.StepKey;
import com.horus.bap.paymentprocess.domain.model.SubprocessResult;
import java.util.List;
import java.util.Map;

/**
 * On-us rail execution step: re-verifies creditor usability in ledger prior to posting and issues a deterministic
 * rail reference per attempt ({@code {uetr}-{occurrence}}).
 */
public class RailOnUsService implements RailOnUsSteps {

    private final LedgerGateway ledger;

    public RailOnUsService(LedgerGateway ledger) {
        this.ledger = ledger;
    }

    @Override
    public SubprocessResult executeOnUs(String tenantId, String uetr, int occurrence,
                                        String creditorAccountId, String currency) {
        AccountFacts facts = ledger.accountFacts(tenantId, creditorAccountId).orElse(null);
        if (facts == null) {
            return SubprocessResult.refused("REJECTED", "CREDITOR_ACCOUNT_INVALID", List.of(), Map.of("rail", "ONUS"));
        }
        boolean restricted = facts.restrictions() != null && !facts.restrictions().isEmpty();
        if (!"ACTIVE".equalsIgnoreCase(facts.status()) || restricted) {
            return SubprocessResult.refused("REJECTED", "CREDITOR_CANNOT_RECEIVE", List.of(), Map.of("rail", "ONUS"));
        }
        if (currency != null && !currency.isBlank()
                && facts.currency() != null && !currency.equalsIgnoreCase(facts.currency())) {
            return SubprocessResult.refused("REJECTED", "CURRENCY_MISMATCH", List.of(), Map.of("rail", "ONUS"));
        }
        String railRef = StepKey.railInstructionId(uetr, Math.max(1, occurrence));
        return SubprocessResult.ok("ACCEPTED", List.of(), Map.of(
                "rail", "ONUS",
                "railReference", railRef,
                "schemeStatus", "ACCP"));
    }
}
