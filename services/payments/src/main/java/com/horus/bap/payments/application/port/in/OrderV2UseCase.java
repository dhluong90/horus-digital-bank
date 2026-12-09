package com.horus.bap.payments.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.domain.model.v2.HubUpdate;
import com.horus.bap.payments.domain.model.v2.OrderStateV2;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Payment Order v2 (ADR-0008, ADR-0009). The tenant always comes from the caller's token. */
public interface OrderV2UseCase {

    record Create(String tenantId, String paymentId, String paymentType, String partyId, String payeeId, String debtorAccountId,
                  String debtorName, Money amount, Map<String, Object> creditor, String remittance, String creditorReference,
                  String uetr, String endToEndId, LocalDate requestedExecutionDate, String correlationId) {
    }

    /** The order and, while it counts toward the limit, the party's projected daily total with it. */
    record View(PaymentOrderV2 order, Money projectedDailyTotal) {
    }

    record Page(List<View> data, String nextCursor) {
    }

    /** A channel transition without hub contact. */
    enum Step { ACTIVATE, VALIDATE, HOLD_FOR_REVIEW, CLEAR_REVIEW, BLOCK, REQUEST_AUTHORISATION, SIGN, EXPIRE, REJECT }

    record Transition(Step step, String reasonCode, String reasonMessage, String creditorDisplayName, String authorisationRef,
                      String authMethod, Instant signedAt) {
        public static Transition of(Step step) {
            return new Transition(step, null, null, null, null, null, null);
        }
    }

    record Resolve(boolean settled, String evidenceRef, String repairItemId, String makerId, String checkerId, String reasonCode) {
    }

    View create(Create command);

    View get(String tenantId, String paymentId);

    Page page(String tenantId, String partyId, List<OrderStateV2> states, String cursor, int limit);

    View transition(String tenantId, String paymentId, Transition transition, String correlationId);

    /** VALIDATED to AUTHORISED; places the channel hold first when the tenant uses pattern B and none was given. */
    View authorise(String tenantId, String paymentId, String limitReservationId, String holdReference, String correlationId);

    /** The single submission to the hub (D-082). {@code key} is the caller's Idempotency-Key. */
    View submitToHub(String tenantId, String paymentId, String key, String correlationId);

    View queryHubStatus(String tenantId, String paymentId, String correlationId);

    View markStatusUnknown(String tenantId, String paymentId, String correlationId);

    View resolve(String tenantId, String paymentId, Resolve resolve, String correlationId);

    /**
     * Applies one {@code payment-hub.payment.*} event once (inbox on the event id). Returns false for a repeat, an unknown
     * order or a status the ranking drops.
     */
    boolean applyHubEvent(String tenantId, String eventId, String eventType, String paymentId, HubUpdate update, String correlationId);

    /** Releases the channel holds that must go (pattern B); returns how many were released. */
    int releaseHolds(int batch);
}
