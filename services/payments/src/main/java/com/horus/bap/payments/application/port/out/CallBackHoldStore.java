package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.CallBackHold;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** The call-back holds and their append-only audit (#304). Every query is for one tenant. */
public interface CallBackHoldStore {

    /** Inserts the hold and its HELD audit row in one statement; false when the payment already has a hold. */
    boolean insert(CallBackHold hold, String actor);

    Optional<CallBackHold> find(String tenantId, String paymentId);

    /** The hold under a row lock, so two decisions on it cannot both win. */
    Optional<CallBackHold> findForUpdate(String tenantId, String paymentId);

    List<CallBackHold> list(String tenantId, CallBackHold.Status status, int limit);

    /** Holds of every tenant that are still HELD and past their expiry, oldest first. */
    List<CallBackHold> findDue(Instant now, int limit);

    /** Writes the decision and its audit row together; false when the hold was no longer HELD. */
    /** The database clock: the one clock every replica of the service agrees on, used to tell whether a hold is past its time. */
    Instant now();

    boolean decide(CallBackHold decided, String actor, String detail);
}
