package com.horus.bap.paymenthubacl.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymenthubacl.domain.model.HubStatus;
import com.horus.bap.paymenthubacl.domain.model.ServiceLevel;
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

    /** The hub's totals over the whole snapshot, one amount per currency. */
    record ControlTotals(long orderCount, List<Money> amounts) {
    }

    record ReportPage(LocalDate businessDate, String snapshotId, Instant snapshotExpiresAt, ControlTotals controlTotals,
                      boolean businessDateClosed, Instant generatedAt, List<ReportOrder> data, String nextCursor, boolean hasNext) {
    }
}
