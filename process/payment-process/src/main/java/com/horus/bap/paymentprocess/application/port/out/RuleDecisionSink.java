package com.horus.bap.paymentprocess.application.port.out;

import com.horus.bap.paymentprocess.domain.model.RuleDecisionRecord;

/** Where rule decisions are reported: the trace of the payments service. */
public interface RuleDecisionSink {

    /**
     * Posts one decision. Returns normally when payments has it (new or already recorded). Throws
     * {@link DownstreamUnavailableException} for anything worth trying again, and {@link Rejected} when payments will never take it.
     */
    void post(RuleDecisionRecord decision);

    /** Payments answered that this decision is not acceptable; a retry cannot change that. */
    final class Rejected extends RuntimeException {
        public Rejected(String message) {
            super(message);
        }
    }
}
