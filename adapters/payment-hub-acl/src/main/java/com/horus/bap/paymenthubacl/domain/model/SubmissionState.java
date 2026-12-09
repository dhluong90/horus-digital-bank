package com.horus.bap.paymenthubacl.domain.model;

/** Where one submission stands in the ACL's message log. */
public enum SubmissionState {
    /** Written before the hub call; the call is running. */
    SUBMITTING,
    /** The hub acknowledged it (ACTC, ACCP or PDNG). */
    ACKNOWLEDGED,
    /** The hub refused it at submission. */
    REJECTED,
    /** The hub was not reachable; nothing left the ACL. */
    NOT_SENT,
    /** The hub did not answer in time; the outcome is not known and the order is never resubmitted. */
    UNCONFIRMED,
    /** Refused by the ACL because it first saw the submission after {@code validUntil}. */
    REFUSED_VALID_UNTIL
}
