package com.horus.bap.paymentprocess.domain.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Single structured output returned by every payment subprocess as {@code result} (ADR-0007 D2.2 and D2.9).
 */
public record SubprocessResult(String outcome, String reasonCode, List<StageDecision> decisions, Map<String, Object> facts) {

    public static final String OUTCOME_SKIPPED = "SKIPPED";
    public static final String REASON_STAGE_DISABLED = "STAGE_DISABLED";

    public SubprocessResult {
        if (outcome == null || outcome.isBlank()) {
            throw new IllegalArgumentException("outcome is required");
        }
        reasonCode = reasonCode == null ? "" : reasonCode;
        decisions = decisions == null ? List.of() : List.copyOf(decisions);
        facts = facts == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(facts));
    }

    public static SubprocessResult ok(String outcome, List<StageDecision> decisions, Map<String, Object> facts) {
        return new SubprocessResult(outcome, "", decisions, facts);
    }

    public static SubprocessResult refused(String outcome, String reasonCode, List<StageDecision> decisions, Map<String, Object> facts) {
        return new SubprocessResult(outcome, reasonCode, decisions, facts);
    }

    public static SubprocessResult skipped() {
        // No customer fact was read, so the segment is empty: the limit step then matches no segment row and falls to the retail one (#309).
        return new SubprocessResult(OUTCOME_SKIPPED, REASON_STAGE_DISABLED, List.of(), Map.of("segment", ""));
    }

    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("outcome", outcome);
        map.put("reasonCode", reasonCode);
        map.put("decisions", decisions.stream().map(StageDecision::toMap).toList());
        map.put("facts", facts);
        return Collections.unmodifiableMap(map);
    }

    public static SubprocessResult fromMap(Object raw) {
        if (!(raw instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("subprocess result must be a map");
        }
        Object outcomeObj = map.get("outcome");
        String outcome = outcomeObj == null ? null : outcomeObj.toString();
        Object reasonObj = map.get("reasonCode");
        String reasonCode = reasonObj == null ? "" : reasonObj.toString();

        List<StageDecision> parsedDecisions = new ArrayList<>();
        Object decisionsObj = map.get("decisions");
        if (decisionsObj instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> entry) {
                    parsedDecisions.add(StageDecision.fromMap(entry));
                } else {
                    throw new IllegalArgumentException("decision entry must be a map");
                }
            }
        }

        Map<String, Object> parsedFacts = new LinkedHashMap<>();
        Object factsObj = map.get("facts");
        if (factsObj instanceof Map<?, ?> factsMap) {
            factsMap.forEach((k, v) -> parsedFacts.put(String.valueOf(k), v));
        }

        return new SubprocessResult(outcome, reasonCode, parsedDecisions, parsedFacts);
    }
}
