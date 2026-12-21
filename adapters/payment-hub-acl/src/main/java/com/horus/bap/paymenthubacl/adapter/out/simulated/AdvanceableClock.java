package com.horus.bap.paymenthubacl.adapter.out.simulated;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The service clock: the system clock plus an offset that only the simulator's control API moves forward (#353). With the
 * offset at zero it is the system clock, so a deployment that never calls the control API reads real time. The offset
 * only grows: the clock never goes back, so no timestamp the service has written lies in its future.
 */
public final class AdvanceableClock extends Clock {

    private static final Duration MAX_STEP = Duration.ofDays(31);

    private final Clock base;
    private final ZoneId zone;
    private final AtomicLong offsetMillis = new AtomicLong();

    public AdvanceableClock() {
        this(Clock.systemUTC());
    }

    public AdvanceableClock(Clock base) {
        this(base, base.getZone());
    }

    private AdvanceableClock(Clock base, ZoneId zone) {
        this.base = base;
        this.zone = zone;
    }

    /** Moves the clock forward by {@code by}, between one second and 31 days; returns the new time. */
    public Instant advance(Duration by) {
        if (by == null || by.compareTo(Duration.ofSeconds(1)) < 0 || by.compareTo(MAX_STEP) > 0) {
            throw new IllegalArgumentException("the step must be between 1 second and 31 days");
        }
        offsetMillis.addAndGet(by.toMillis());
        return instant();
    }

    @Override
    public ZoneId getZone() {
        return zone;
    }

    @Override
    public Clock withZone(ZoneId newZone) {
        return new View(this, newZone);
    }

    @Override
    public Instant instant() {
        return base.instant().plusMillis(offsetMillis.get());
    }

    /** The same moving time in another zone. */
    private static final class View extends Clock {
        private final AdvanceableClock source;
        private final ZoneId zone;

        View(AdvanceableClock source, ZoneId zone) {
            this.source = source;
            this.zone = zone;
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId newZone) {
            return new View(source, newZone);
        }

        @Override
        public Instant instant() {
            return source.instant();
        }
    }
}
