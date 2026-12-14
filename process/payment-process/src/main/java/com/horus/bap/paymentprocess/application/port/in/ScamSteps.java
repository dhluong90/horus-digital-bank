package com.horus.bap.paymentprocess.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.out.CallBackHoldGateway.Hold;
import java.time.Instant;
import java.util.List;

/** Application steps of the scam stage and the call-back hold in {@code payment-order} (#304). */
public interface ScamSteps {

    /** What the {@code pay-scam-signals} and {@code pay-scam-outcome} rule sets decide on. When the stage is off every signal is neutral. */
    record Facts(boolean enabled, boolean ownAccount, boolean newPayee, long deviceAgeHours, int velocityCount24h, int payeeRiskScore,
                 boolean muleListed, int warnScore, int holdScore, List<String> fraudSignals, Instant at) {
    }

    /**
     * Reads the device age, the customer's recent payments and the fraud adapter's assessment. An adapter that cannot answer fails the
     * step, so the engine retries it and the payment does not go on unscored.
     */
    Facts facts(String tenantId, String paymentId, String customerId, String deviceId, String paymentType, boolean newPayee,
                String creditorAccountId, String bankCode, Money amount);

    /**
     * Opens the hold at payments, which pins the limit reservation, and keeps it for the case read. {@code heldAt} is the time of
     * {@link #facts}, so an engine retry sends the same request and payments replays it.
     */
    Hold openHold(String tenantId, String paymentId, String customerId, String reservationId, Money amount, int points,
                  List<String> signals, Instant heldAt);

    /** Reads the hold (payments expires it when due) and keeps it for the case read. */
    Hold settleHold(String tenantId, String paymentId);
}
