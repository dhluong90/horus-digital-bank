package com.horus.bap.payments.domain.model.ops;

import com.horus.bap.payments.domain.model.v2.HubStatus;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * The hub's order report for one business day, every page together (contract of #351, payment-hub-acl 1.3.0). It is the evidence
 * of record (D-126). {@code totals} are the hub's own control totals by status class; {@code oursOnly} are the orders the ACL sent
 * that the report does not list.
 */
public record HubReport(LocalDate businessDate, String snapshotId, String dayStatus, Instant cutOffAt, Instant lastChangeAt,
                        Instant generatedAt, long orderCount, Map<StatusClass, ClassTotal> totals, List<Line> lines,
                        List<OursOnly> oursOnly, long oursOnlyCount) {

    /** The count and the sum per currency of one status class. */
    public record ClassTotal(long count, Map<String, Long> minorByCurrency) {
    }

    public record Line(String endToEndId, String uetr, String hubReference, HubStatus hubStatus, String reasonCode, String isoReasonCode,
                       String currency, long amountMinor, String serviceLevel, boolean submissionSeen, String settlementCycle,
                       Instant statusAt) {
    }

    /** An order the ACL sent in the day that the report does not list, with the ACL's own reading of why. */
    public record OursOnly(String paymentId, String endToEndId, String classification, Instant sentAt) {
    }
}
