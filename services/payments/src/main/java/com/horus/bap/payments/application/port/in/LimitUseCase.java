package com.horus.bap.payments.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.domain.model.AppliedLimits;
import com.horus.bap.payments.domain.model.LimitCounter;
import com.horus.bap.payments.domain.model.LimitReservation;
import java.time.Instant;
import java.time.LocalDate;

/** Reserve and release daily limit counter headroom atomically (W22). */
public interface LimitUseCase {

    record Reserve(
        String tenantId,
        String reservationKey,
        String paymentId,
        String partyId,
        String limitType,
        LocalDate businessDate,
        Money amount,
        Money limit,
        Instant expiresAt,
        String correlationId,
        String channel
    ) {
        public Reserve(String tenantId, String reservationKey, String paymentId, String partyId, String limitType,
                       LocalDate businessDate, Money amount, Money limit, Instant expiresAt, String correlationId) {
            this(tenantId, reservationKey, paymentId, partyId, limitType, businessDate, amount, limit, expiresAt,
                correlationId, null);
        }
    }

    record ReleaseByKey(
        String tenantId,
        String reservationKey,
        String correlationId
    ) {}

    record ReleaseById(
        String tenantId,
        String reservationId,
        String correlationId
    ) {}

    record ReleaseResult(
        String reservationKey,
        String reservationId,
        String status,
        Money reservedTotal
    ) {}

    record ReservationView(
        LimitReservation reservation,
        Money reservedTotal
    ) {}

    ReservationView reserve(Reserve command);

    ReleaseResult releaseById(ReleaseById command);

    ReleaseResult releaseByKey(ReleaseByKey command);

    ReservationView getReservation(String tenantId, String reservationId);

    /**
     * Whether a payment that waited still fits the limits of now (#716).
     *
     * @param refusal null when it fits
     * @param counted what was counted on the day of its reservation up to and including this payment, over all channels
     */
    record SendLimits(Refusal refusal, Money counted) {
    }

    enum Refusal { PER_PAYMENT_LIMIT_EXCEEDED, LIMIT_EXCEEDED }

    /**
     * Compares the payment with the bank's caps of its channel and the customer's own limit as they are now. What was reserved after this
     * payment is not counted, so a payment that fitted when it was made still fits unless a limit was lowered (#716).
     *
     * @throws com.horus.bap.payments.application.service.LimitReservationLapsed when the reservation is unknown, ended, or belongs to another
     *         payment or party
     */
    SendLimits checkBeforeSending(String tenantId, String paymentId, String partyId, String reservationId, String channel);

    /** The bank caps and the customer's own limit that apply to a payment on this channel; every cap when the channel is null. */
    AppliedLimits getAppliedLimits(String tenantId, String partyId, String limitType, String channel, String currency);

    LimitCounter getCounter(String tenantId, String partyId, String limitType, LocalDate businessDate, String currency);
}
