package com.horus.bap.iam.application.port.out;

import java.util.function.Supplier;

/** Runs work in one database transaction that commits when the work returns. */
public interface Transactions {

    <T> T inTransaction(Supplier<T> work);
}
