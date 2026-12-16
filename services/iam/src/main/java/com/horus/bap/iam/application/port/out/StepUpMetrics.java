package com.horus.bap.iam.application.port.out;

/** Counters for step-up events that are not worth an audit row each. */
public interface StepUpMetrics {

    StepUpMetrics NONE = () -> {
    };

    /** A start refused while the customer is locked out, after the first one in the window was audited. */
    void refusedStartNotAudited();
}
