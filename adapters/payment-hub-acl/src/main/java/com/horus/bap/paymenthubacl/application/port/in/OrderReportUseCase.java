package com.horus.bap.paymenthubacl.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymenthubacl.domain.model.HubStatus;
import com.horus.bap.paymenthubacl.domain.model.ServiceLevel;
import com.horus.bap.paymenthubacl.domain.model.StatusClass;
import com.horus.bap.paymenthubacl.domain.model.SubmissionState;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** The hub's daily order report (#351): one snapshot of the hub's orders for a business date, read in pages. */
public interface OrderReportUseCase {

    /**
     * One page. With no {@code cursor} it opens a snapshot, or reuses the caller's open one for the same date and service
     * level; with a cursor it reads the next page of the snapshot the cursor names.
     *
     * @param callerId the calling client; a snapshot is bound to it
     * @throws com.horus.bap.commons.web.ProblemException {@code 400} for a future date or a bad limit, {@code 410
     *         REPORT_SNAPSHOT_EXPIRED}, {@code 422 VALIDATION_FAILED} for another caller's cursor, {@code 422
     *         CAPABILITY_NOT_SUPPORTED}, {@code 429 REPORT_SNAPSHOT_LIMIT}
     */
    ReportPage page(String tenantId, String callerId, LocalDate businessDate, ServiceLevel serviceLevel, String cursor, int limit);

    /** An order as the report shows it; {@code submissionSeen} is false for an order this ACL never forwarded. */
    record ReportOrder(String endToEndId, String uetr, String hubReference, HubStatus hubStatus, String reasonCode,
                       String isoReasonCode, Money amount, ServiceLevel serviceLevel, boolean submissionSeen,
                       String settlementCycle, Instant statusAt) {
    }

    /**
     * The hub's totals over the whole snapshot: per status class, so each ties to what the bank holds for it, and {@code amounts},
     * the sum of every order per currency whatever its class, kept for the first version of the contract; it ties to nothing.
     */
    record ControlTotals(long orderCount, List<Money> amounts, List<StatusTotal> byStatusClass) {
    }

    /** The count of one status class and its sum per currency; every class is listed, with zero when it has no order. */
    record StatusTotal(StatusClass statusClass, long orderCount, List<Money> amounts) {
    }

    /** OPEN: the day is running, and the report changes. CLOSED_PROVISIONAL: the day's orders are complete, but a return can still follow. */
    enum DayStatus {
        OPEN, CLOSED_PROVISIONAL
    }

    /** How the ACL classifies an order it sent that the hub's report does not list. */
    enum OursOnlyClass {
        /** Sent within the grace period of the report: it may still be on its way. */
        IN_FLIGHT,
        /** Sent shortly before the cut-off: the hub may report it under the next business date. */
        ROLLS_TO_NEXT_DAY,
        /** Sent earlier and still not listed: ask the hub by status query, and treat `NOT_FOUND` as an exception to work. */
        EXCEPTION
    }

    /** An order sent through this ACL that the hub's report does not list. */
    record OursOnlyOrder(String paymentId, String endToEndId, String uetr, ServiceLevel serviceLevel, SubmissionState state,
                         Instant sentAt, OursOnlyClass classification) {
    }

    /** The ours-only side, whole on the first page of a snapshot (at most {@code items.size()} shown; {@code count} is the full count). */
    record OursOnly(long count, boolean truncated, List<OursOnlyOrder> items) {
    }

    /**
     * {@code cutOffAt} is the end of the business date on the hub's clock; {@code lastChangeAt} is the latest status time of the
     * day's orders, a revision marker: a later snapshot with a later value has changed (a late return, for example).
     * {@code oursOnly} is null on every page but the first.
     */
    record ReportPage(LocalDate businessDate, String snapshotId, Instant snapshotExpiresAt, ControlTotals controlTotals,
                      DayStatus dayStatus, Instant cutOffAt, Instant lastChangeAt, Instant generatedAt, OursOnly oursOnly,
                      List<ReportOrder> data, String nextCursor, boolean hasNext) {
    }
}
