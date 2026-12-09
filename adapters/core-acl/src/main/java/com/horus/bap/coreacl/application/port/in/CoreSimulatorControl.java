package com.horus.bap.coreacl.application.port.in;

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

    String describe(String tenantId);

    /** Restores the seeded accounts and forgets every hold of the tenant. */
    void reset(String tenantId);
}
