package com.horus.bap.paymentprocess.application.port.out;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import java.util.List;

/** The call-back hold of the payments service (#304, D-105). Throws {@link DownstreamUnavailableException} when payments is down. */
public interface CallBackHoldGateway {

    /** The state the process needs; payments keeps the score and signals for the operator and never returns them here. */
    record Hold(String status, Instant callBackBy, Instant holdExpiresAt) {
    }

    Hold open(String tenantId, String idempotencyKey, String paymentId, String partyId, String reservationId, Money amount, int score,
              List<String> signals, Instant callBackBy, Instant holdExpiresAt);

    /** Reads the hold; payments expires it first when it is past its time. */
    Hold settle(String tenantId, String paymentId);
}
