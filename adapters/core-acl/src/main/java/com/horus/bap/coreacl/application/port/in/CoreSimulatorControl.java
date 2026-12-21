package com.horus.bap.coreacl.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.coreacl.domain.model.CoreAccount;
import java.util.List;

/**
 * The control API of the {@code simulated} core: tests and demos set the core's mode and script the hard cases. It exists
 * only when the backend is {@code simulated} and the control switch is on; no bank profile turns it on.
 */
public interface CoreSimulatorControl {

    /** A null leaves the setting unchanged. {@code available=false}: every call is 503. {@code nativeIdempotency=false}: the "old core" mode. */
    void mode(String tenantId, Boolean available, Boolean nativeIdempotency);

    /** The next place call times out: BEFORE_APPLY (nothing placed) or AFTER_APPLY (placed, the answer lost). */
    void nextPlaceTimesOut(String tenantId, String when);

    /** The core's own debit consumes the hold, as a payment hub that consumes holds does on settlement. */
    void consume(String tenantId, String holdId);

    /** Sets an account's status, restrictions and ledger balance; a null leaves it unchanged. */
    void account(String tenantId, String accountId, String status, List<String> restrictions, Long balanceMinor);

    /** The account as the simulated hub reads it for its funds check (#348); not the {@code /core/v1} product read. */
    CoreAccount view(String tenantId, String accountId);

    /**
     * Books a debit or a credit that another simulator settled, once per {@code reference} (#348): the simulated hub
     * books a settled payment with its hub reference and a return with the return reference. A replay of the same
     * reference and body changes nothing and answers the stored booking; the same reference with another body is a
     * conflict. A debit naming an active hold consumes that hold in the same step, so the money is not taken twice.
     */
    Booking book(String tenantId, String accountId, BookingRequest request);

    /**
     * A booking request. {@code direction} is DEBIT or CREDIT; {@code holdId} only on a debit. The optional fields describe the
     * entry the core keeps: {@code entryType} (a debit defaults to PAYMENT, or HOLD_CAPTURE with a hold; a credit to CREDIT),
     * the other party's raw name, the payer's raw note, the core's own description and our end-to-end id. The raw texts stay in the
     * simulator; the entries read masks and cleans them.
     */
    record BookingRequest(String reference, String direction, Money amount, String holdId, String entryType, String counterpartyName,
                          String payerNote, String description, String endToEndId) {

        public BookingRequest(String reference, String direction, Money amount, String holdId) {
            this(reference, direction, amount, holdId, null, null, null, null, null);
        }
    }

    /** A stored booking and the account's balances right after it. {@code replayed} is true for a replay. */
    record Booking(String reference, String accountId, String direction, Money amount, String holdId, boolean replayed,
                   Money balance, Money availableBalance) {
    }

    /**
     * Moves the core's clock forward by {@code by} (1 second to 31 days), so bookings, hold expiry and entry dates read the
     * moved time (#353). The clock is the service's, not the tenant's, and never goes back.
     *
     * @return the clock after the move
     * @throws IllegalStateException when this deployment's clock cannot be moved
     */
    java.time.Instant advanceClock(java.time.Duration by);

    String describe(String tenantId);

    /** Restores the seeded accounts and forgets every hold of the tenant. */
    void reset(String tenantId);
}
