package com.horus.bap.payments.application.port.in;

import com.horus.bap.commons.money.Money;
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
        String correlationId
    ) {}

    record ReleaseByKey(
        String tenantId,
        String reservationKey,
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

    ReleaseResult releaseByKey(ReleaseByKey command);

    LimitCounter getCounter(String tenantId, String partyId, String limitType, LocalDate businessDate, String currency);
}
