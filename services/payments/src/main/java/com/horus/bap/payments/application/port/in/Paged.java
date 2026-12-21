package com.horus.bap.payments.application.port.in;

import java.util.List;

/** One page of a cursor-paged list. {@code nextCursor} is null on the last page; it is opaque to the caller. */
public record Paged<T>(List<T> data, String nextCursor) {
}
