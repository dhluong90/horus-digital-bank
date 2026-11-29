package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.paymentprocess.application.port.in.PostingSteps;
import com.horus.bap.paymentprocess.application.port.out.LedgerGateway;
import com.horus.bap.paymentprocess.application.port.out.LedgerGateway.PostingResult;
import com.horus.bap.paymentprocess.domain.model.SubprocessResult;
import java.util.List;
import java.util.Map;

/** Posts reserved funds against the configured posting scheme and returns canonical {@link SubprocessResult}. */
public class PostingService implements PostingSteps {

    private final LedgerGateway ledger;

    public PostingService(LedgerGateway ledger) {
        this.ledger = ledger;
    }

    @Override
    public SubprocessResult post(String tenantId, String key, String paymentType,
                                 String holdId, String postingScheme, String creditorAccountId) {
        String effectiveScheme = resolveScheme(postingScheme, paymentType);
        PostingResult res = ledger.captureWithScheme(tenantId, key, holdId, creditorAccountId, effectiveScheme);
        return SubprocessResult.ok(
                res.outcome(),
                List.of(),
                Map.of(
                        "journalId", res.journalId() == null ? "" : res.journalId(),
                        "coreJournalId", res.coreJournalId() == null ? "" : res.coreJournalId(),
                        "postingScheme", res.postingScheme() == null ? effectiveScheme : res.postingScheme()));
    }

    private static String resolveScheme(String explicitScheme, String paymentType) {
        if (explicitScheme != null && !explicitScheme.isBlank()) {
            return explicitScheme;
        }
        if ("SG_BILL".equals(paymentType) || "BILL_PAYMENT".equals(paymentType)) {
            return "ONUS_BILL";
        }
        return "ONUS_TRANSFER";
    }
}
