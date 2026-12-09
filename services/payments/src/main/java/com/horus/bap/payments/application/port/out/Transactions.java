package com.horus.bap.payments.application.port.out;

import java.util.function.Supplier;

/** Runs work in one database transaction, so a service can keep calls to other systems outside it. */
public interface Transactions {

    <T> T inTransaction(Supplier<T> work);
}
