package com.horus.bap.iam.domain.model;

/** Life of a step-up challenge. Only PENDING may be verified and only VERIFIED may be used, once. */
public enum StepUpStatus {
    PENDING,
    VERIFIED,
    CONSUMED,
    LOCKED,
    EXPIRED,
    REVOKED
}
