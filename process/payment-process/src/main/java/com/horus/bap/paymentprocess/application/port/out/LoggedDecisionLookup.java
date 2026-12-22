package com.horus.bap.paymentprocess.application.port.out;

import java.time.Instant;
import java.util.Optional;

/** Reads a decision the Rule Engine logged, with when it was taken and when its rule set version was published. */
public interface LoggedDecisionLookup {

    /** What the log says: the rule set version that decided, the rule that matched, the answer; {@code publishedAt} is null when unknown. */
    record Logged(String ruleSet, int version, String outcome, String ruleId, Instant decidedAt, Instant publishedAt) {
    }

    Optional<Logged> find(String tenantId, String decisionId);
}
