package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.out.OrderReferences.Position;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * Where the next page of the activity goes on: the core's own cursor for its entries, and the place reached among the payments that were not
 * sent. It holds nothing secret and proves nothing: every read is limited to the caller's own account.
 *
 * @param before null for a cursor of the core alone, as given before payments that were not sent were listed
 * @param core   the core's cursor; null on the first page, and when the core has no more entries
 */
record ActivityCursor(Position before, String core) {

    private static final String MARK = "n1.";
    /** Later than every payment. */
    private static final Position TOP = new Position(Instant.parse("9999-12-31T00:00:00Z"), "");
    private static final ActivityCursor FIRST = new ActivityCursor(TOP, null);

    static ActivityCursor parse(String text) {
        if (text == null || text.isBlank()) {
            return FIRST;
        }
        if (!text.startsWith(MARK)) {
            return new ActivityCursor(null, text);
        }
        String[] parts = text.split("\\.", 4);
        if (parts.length != 4 || !parts[2].matches("[0-9A-Za-z_]{0,64}")) {
            throw new IllegalArgumentException("not a cursor of this list");
        }
        Instant at = Instant.EPOCH.plus(Long.parseLong(parts[1]), ChronoUnit.MICROS); // a NumberFormatException is an IllegalArgumentException
        if (at.isAfter(TOP.at()) || at.isBefore(Instant.EPOCH)) {
            throw new IllegalArgumentException("not a cursor of this list");
        }
        return new ActivityCursor(new Position(at, parts[2]), parts[3].isEmpty() ? null : parts[3]);
    }

    /** True on a page after the core's last entry. */
    boolean coreDone() {
        return core == null && before != TOP;
    }

    String text() {
        return MARK + ChronoUnit.MICROS.between(Instant.EPOCH, before.at()) + "." + before.paymentId() + "." + (core == null ? "" : core);
    }
}
