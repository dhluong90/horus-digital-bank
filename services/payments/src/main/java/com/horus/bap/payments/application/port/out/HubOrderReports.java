package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.ops.HubReport;
import java.time.LocalDate;

/** The hub's daily order report through {@code payment-hub-acl} (#351). Reads every page of one snapshot; called outside any transaction. */
public interface HubOrderReports {

    /** The backend gives no report ({@code 422 CAPABILITY_NOT_SUPPORTED}). */
    final class NotSupported extends RuntimeException {
        public NotSupported(String message) {
            super(message);
        }
    }

    /** The report could not be read in full: a page failed, the snapshot expired twice, or the day is larger than the limit. Never read as "missing". */
    final class Incomplete extends RuntimeException {
        public Incomplete(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** The whole report of the day. @throws Incomplete when any page could not be read; @throws NotSupported when the hub gives no report */
    HubReport read(String tenantId, LocalDate businessDate, int pageSize, int maxLines);
}
