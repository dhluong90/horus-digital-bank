package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.in.ScreeningSteps;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort.ScreeningDecision;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort.ScreeningDirection;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort.ScreeningRequest;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort.ScreeningStatus;

/** Asks the screening port about the creditor and hands its answer to the {@code pay-screening} rule set. */
public class ScreeningService implements ScreeningSteps {

    /** The type the {@code pay-screening} rule set exempts (SCR-OWN-TRANSFER-SKIP); keep the two in step. */
    static final String OWN_TRANSFER = "OWN_TRANSFER";

    private final ScreeningPort screening;

    public ScreeningService(ScreeningPort screening) {
        this.screening = screening;
    }

    @Override
    public Answer screen(String tenantId, String paymentId, String paymentType, String customerId, String creditorName, Money amount) {
        if (OWN_TRANSFER.equals(paymentType)) {
            return new Answer("NONE", "");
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
}
