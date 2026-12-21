package com.horus.bap.payments.domain.model.ops;

import com.horus.bap.payments.domain.model.v2.HubStatus;
import java.time.Instant;

/**
 * One stored answer of the hub's status query for the order of a repair case (D-126). The operator never types a status: only a
 * stored answer is evidence. {@code source} says whether an operator asked, or the approval asked again because the stored answer was old.
 */
public record HubCheck(String tenantId, String checkId, String caseId, String paymentId, HubStatus hubStatus, String hubReference,
                       Instant hubStatusAt, boolean submissionSeen, boolean finalStatus, String reasonCode, String isoReasonCode,
                       Instant checkedAt, String checkedBy, Source source) {

    public enum Source { OPERATOR_CHECK, APPROVAL_RECHECK }

    /** The hub says the order settled (ACSC) and names its reference: the only answer that may resolve an order as settled. */
    public boolean saysSettled() {
        return hubStatus == HubStatus.ACSC && hubReference != null && !hubReference.isBlank();
    }

    /** The hub refused the order: the answer that may resolve it as failed. */
    public boolean saysRejected() {
        return hubStatus == HubStatus.RJCT;
    }

    /** The hub has no such order: the answer that may release an order it never took. */
    public boolean saysUnknownToHub() {
        return hubStatus == HubStatus.NOT_FOUND;
    }
}
