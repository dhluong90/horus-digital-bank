package com.horus.bap.paymentprocess.domain.model;

/** The outcome of the limit rule set and the version that produced it. */
public record LimitDecision(String ruleSet, int ruleSetVersion, String outcome, String ruleId) {
}
