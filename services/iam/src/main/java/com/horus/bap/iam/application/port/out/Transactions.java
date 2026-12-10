package com.horus.bap.iam.application.port.out;

import java.util.function.Supplier;

/** Database transactions for the application layer. */
public interface Transactions {

    /** Runs work in one transaction that commits when the work returns. */
    <T> T inTransaction(Supplier<T> work);

    /** Runs the action after the current transaction commits, or at once when none is active. Never under a lock. */
    void afterCommit(Runnable action);
}
