package com.horus.bap.customer.application.port.out.screening;

import java.util.function.Supplier;

/** One local transaction around a unit of work. */
public interface Tx {

    <T> T run(Supplier<T> work);

    /** A separate transaction that commits even if the caller's transaction rolls back (a refusal must leave a trace). */
    <T> T runSeparate(Supplier<T> work);
}
