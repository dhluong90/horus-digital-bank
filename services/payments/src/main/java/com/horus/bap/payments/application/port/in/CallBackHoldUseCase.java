package com.horus.bap.payments.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.domain.model.CallBackHold;
import java.time.Instant;
import java.util.List;

/** Call-back holds (#304, D-105): payment-process opens and settles them; an operator releases or cancels them (D-101). */
public interface CallBackHoldUseCase {

    record Open(String tenantId, String paymentId, String partyId, String reservationId, Money amount, int score, List<String> signals,
                Instant callBackBy, Instant holdExpiresAt, String actor, String correlationId) {
    }

    /**
     * @param actor         the operator's token subject
     * @param actorCustomer the operator's own customer id when the token has one, else null; an operator can never decide their own hold
     */
    record Decide(String tenantId, String paymentId, String reason, String actor, String actorCustomer, String correlationId) {
    }

    /** Holds the payment and pins its limit reservation; replay for the same payment returns the existing hold. */
    CallBackHold open(Open command);

    /** The hold as it stands; a HELD hold past {@code holdExpiresAt} is expired by this read, with the system as the actor. */
    CallBackHold settle(String tenantId, String paymentId, String correlationId);

    /** Operator: lets the payment go on. 409 when the hold is no longer HELD. */
    CallBackHold release(Decide command);

    /** Operator: cancels the payment and releases the reservation. 409 when the hold is no longer HELD. */
    CallBackHold cancel(Decide command);

    CallBackHold get(String tenantId, String paymentId);

    List<CallBackHold> list(String tenantId, CallBackHold.Status status, int limit);

    /** Expires every hold past its time (the sweep job); returns how many this run expired. */
    int expireDue(int batch);
}
