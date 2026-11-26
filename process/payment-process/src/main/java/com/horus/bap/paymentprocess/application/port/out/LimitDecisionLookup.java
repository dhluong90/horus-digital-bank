package com.horus.bap.paymentprocess.application.port.out;

import com.horus.bap.paymentprocess.domain.model.LimitDecision;
import java.util.Optional;

/** Reads back a logged rule decision: which rule set version decided, and which rule matched. */
public interface LimitDecisionLookup {

    Optional<LimitDecision> byDecisionId(String tenantId, String decisionId);
}
