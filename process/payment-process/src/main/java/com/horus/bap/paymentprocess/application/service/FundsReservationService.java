package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.in.FundsReservationSteps;
import com.horus.bap.paymentprocess.application.port.out.LedgerGateway;
import com.horus.bap.paymentprocess.application.port.out.LedgerGateway.HoldResult;
import com.horus.bap.paymentprocess.domain.model.SubprocessResult;
import java.util.List;
import java.util.Map;

/** Places an idempotent ledger hold and returns the canonical reservation {@link SubprocessResult}. */
public class FundsReservationService implements FundsReservationSteps {

    private final LedgerGateway ledger;

    public FundsReservationService(LedgerGateway ledger) {
        this.ledger = ledger;
    }

    @Override
    public SubprocessResult reserveFunds(String tenantId, String key, String paymentId,
                                         String debtorAccountId, Money amount) {
        HoldResult result = ledger.placeHold(tenantId, key, paymentId, debtorAccountId, amount);
        return switch (result) {
            case HoldResult.Held held -> SubprocessResult.ok(
                    held.standIn() ? "STAND_IN_HELD" : "HELD",
                    List.of(),
                    Map.of(
                            "holdId", held.holdId(),
                            "holdExpiresAt", held.expiresAt() == null ? "" : held.expiresAt().toString(),
                            "standIn", held.standIn()));
            case HoldResult.Refused refused -> SubprocessResult.refused(
                    "REFUSED",
                    refused.reasonCode() == null || refused.reasonCode().isBlank()
                            ? "HOLD_REFUSED" : refused.reasonCode(),
                    List.of(),
                    Map.of("standIn", false));
        };
    }
}
