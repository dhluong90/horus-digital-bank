package com.horus.bap.paymentprocess.application.port.in;

/** The process step that reports a rule decision for the trace (#329). */
public interface RuleDecisionSteps {

    /**
     * Queues the decision the engine logged under {@code decisionId} for the payment, in the caller's transaction. A decision the log cannot
     * return is skipped and counted, never fatal: a payment does not stop because its trace is late.
     *
     * @return true when a new decision was queued
     */
    boolean report(String tenantId, String paymentId, String stage, String decisionId);
}
