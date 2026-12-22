package com.horus.bap.paymentprocess.domain.model;

import java.time.Instant;

/**
 * One rule decision as the trace in payments records it: which rule set and version decided, which rule matched and what it answered. It holds
 * no customer name and no account number (#329). {@code decisionKey} is the same for the same decision however often it is reported.
 */
public record RuleDecisionRecord(String tenantId, String paymentId, String decisionKey, String stage, String ruleSet, int ruleSetVersion,
                                 String ruleId, String outcome, String summary, Instant publishedAt, Instant decidedAt) {

    public RuleDecisionRecord {
        require(tenantId, "tenant");
        require(paymentId, "paymentId");
        require(decisionKey, "decisionKey");
        require(stage, "stage");
        require(ruleSet, "ruleSet");
        require(outcome, "outcome");
        if (ruleSetVersion < 1) {
            throw new IllegalArgumentException("ruleSetVersion must be at least 1");
        }
        if (decidedAt == null) {
            throw new IllegalArgumentException("decidedAt is required");
        }
    }

    /** The key is the stage and the engine's decision id, so a step that runs twice reports one decision. */
    public static String keyOf(String stage, String decisionId) {
        return stage + ":" + decisionId;
    }

    private static void require(String v, String name) {
        if (v == null || v.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
    }
}
