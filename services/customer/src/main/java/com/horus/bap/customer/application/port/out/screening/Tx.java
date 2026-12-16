package com.horus.bap.customer.application.port.out.screening;

import java.util.function.Supplier;

/** One local transaction around a unit of work. */
public interface Tx {

    <T> T run(Supplier<T> work);
}
