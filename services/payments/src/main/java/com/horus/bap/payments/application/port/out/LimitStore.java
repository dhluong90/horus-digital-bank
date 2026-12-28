package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.LimitCounter;
import com.horus.bap.payments.domain.model.LimitReservation;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface LimitStore {

    void ensureCounter(String tenantId, String partyId, String limitType, LocalDate businessDate, String currency, Instant now);

    Optional<LimitCounter> findCounter(String tenantId, String partyId, String limitType, LocalDate businessDate, String currency);

    Optional<LimitCounter> findCounterForUpdate(String tenantId, String partyId, String limitType, LocalDate businessDate, String currency);

    void updateCounter(LimitCounter counter);

    /** The payment type of the order, empty when this tenant has no such order. */
    Optional<String> findPaymentType(String tenantId, String paymentId);

    void insertReservation(LimitReservation reservation);

    Optional<LimitReservation> findReservation(String tenantId, String reservationId);

    Optional<LimitReservation> findReservationForUpdate(String tenantId, String reservationId);

    Optional<LimitReservation> findReservationByKeyForUpdate(String tenantId, String reservationKey);

    List<LimitReservation> findExpiredForCounterForUpdate(
        String tenantId, String partyId, String limitType, LocalDate businessDate, String currency, Instant now);

    void updateReservation(LimitReservation reservation);

    /** What still counts on the day of this reservation, in its counter, up to and including this reservation. */
    com.horus.bap.commons.money.Money countedUpTo(LimitReservation reservation);

    /** Unpinned RESERVED reservations of every tenant whose expiry has passed by the database clock, oldest first. */
    List<LimitReservation> findDueForSweep(int limit);

    /** The reservation under a row lock, only while it is still unpinned, RESERVED and past its expiry by the database clock. */
    Optional<LimitReservation> findDueForUpdate(String tenantId, String reservationId);
}
