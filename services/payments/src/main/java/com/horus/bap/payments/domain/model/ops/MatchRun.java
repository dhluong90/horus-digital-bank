package com.horus.bap.payments.domain.model.ops;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

/**
 * The result of matching our orders to the hub's report for one business day and tenant. A run is read-only evidence: it changes
 * no order, opens no case. One run exists per tenant, day and report revision ({@code lastChangeAt}); asking again for the same
 * report returns it, and a later change at the hub (a return after close) makes a new revision.
 */
public record MatchRun(String tenantId, String runId, LocalDate businessDate, int revision, String dayStatus, Instant cutOffAt,
                       Instant lastChangeAt, String snapshotId, Instant generatedAt, int ourCount, int hubCount, int matched, int mismatched,
                       int hubOnly, int oursOnlyExceptions, int oursOnlyPending, boolean totalsAgree,
                       Map<StatusClass, HubReport.ClassTotal> hubTotals, Map<StatusClass, HubReport.ClassTotal> ourTotals, String startedBy,
                       Instant createdAt) {

    /** Every order agrees, nothing is missing on either side and the control totals tie. */
    public boolean allAgree() {
        return mismatched == 0 && hubOnly == 0 && oursOnlyExceptions == 0 && totalsAgree;
    }
}
