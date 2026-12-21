package com.horus.bap.payments.domain.model.ops;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

/**
 * The result of matching our orders to the hub's report for one business day and tenant. A run is read-only evidence: it changes
 * no order, opens no case. One run exists per tenant, day and report revision ({@code lastChangeAt}); asking again for the same
 * report and the same orders of ours returns it; a later change at the hub (a return after close) or on our side (a repair applied) makes a
 * new revision, which marks the lines that changed since the previous one. {@code oursFingerprint} is a hash of our side of the day.
 */
public record MatchRun(String tenantId, String runId, LocalDate businessDate, int revision, String dayStatus, Instant cutOffAt,
                       Instant lastChangeAt, String snapshotId, Instant generatedAt, int ourCount, int hubCount, int matched, int mismatched,
                       int hubOnly, int oursOnlyExceptions, int oursOnlyPending, int changedAfterClose,
                       boolean totalsAgree, boolean differenceExplained, boolean settledAgrees,
                       Map<StatusClass, HubReport.ClassTotal> hubTotals, Map<StatusClass, HubReport.ClassTotal> ourTotals,
                       Map<StatusClass, HubReport.ClassTotal> totalsDifference, String oursFingerprint, String startedBy, Instant createdAt) {

    /**
     * Every order agrees, nothing is missing on either side, and the difference between our totals and the hub's is explained by lines
     * that are expected (orders in flight). {@code totalsAgree} is the plain tie, ours against the hub's declared totals, per class and
     * currency; {@code settledAgrees} is the same for the settled class alone.
     */
    public boolean allAgree() {
        return mismatched == 0 && hubOnly == 0 && oursOnlyExceptions == 0 && differenceExplained;
    }
}
