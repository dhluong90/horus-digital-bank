package com.horus.bap.payments.application.port.out;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** The days the daily match owns (#734). Shared by every copy of the service, so a day is claimed by one copy at a time. */
public interface MatchScheduleStore {

    /** A day that is due: the tenant, the day to match, when it was due, how many tries it has had and when the first try was made. */
    record Due(String tenantId, LocalDate businessDate, Instant dueAt, int attempts, Instant firstAttemptAt) {
    }

    /** A day that was given up: it did not run. */
    record Missed(String tenantId, LocalDate businessDate, Instant dueAt, int attempts, String reason, Instant at) {
    }

    /** When the timer first saw the tenant; stores {@code now} if it has not seen it before. */
    Instant firstSeen(String tenantId, Instant now);

    /** Makes the day known to the timer, due at {@code dueAt}; false when a copy has already done so. */
    boolean ensure(String tenantId, LocalDate day, Instant dueAt, Instant now);

    /** Ends the day as matched by someone else already (a run of the day exists) so the timer leaves it. */
    void markDone(String tenantId, LocalDate day, String runId, Instant now);

    /** Takes one day that is pending, due and not owned by another copy, and owns it for {@code lease}; empty when there is none. */
    Optional<Due> claim(String tenantId, Instant now, Duration lease);

    void succeeded(String tenantId, LocalDate day, String runId, Instant now);

    /** Keeps the day pending for another try at {@code nextAttemptAt}. */
    void retryLater(String tenantId, LocalDate day, String reason, Instant nextAttemptAt, Instant now);

    /** The day did not run: no more tries. */
    void giveUp(String tenantId, LocalDate day, String reason, Instant now);

    /** The days given up, newest first, that still have no run (a later manual run clears the notice). */
    List<Missed> missed(String tenantId, int limit);

    /** The tenants the timer matches for. */
    interface Tenants {
        List<String> tenants();
    }
}
