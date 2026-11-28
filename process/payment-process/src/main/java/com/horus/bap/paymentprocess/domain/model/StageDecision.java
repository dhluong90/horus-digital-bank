package com.horus.bap.paymentprocess.domain.model;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Single rule evaluation entry recorded in {@link SubprocessResult#decisions()} (ADR-0007 D2.2).
 */
public record StageDecision(String ruleSet, int version, String ruleId) {

    public StageDecision {
        if (ruleSet == null || ruleSet.isBlank()) {
            throw new IllegalArgumentException("ruleSet is required");
        }
        if (version < 0) {
            throw new IllegalArgumentException("version must be >= 0");
        }
    }

    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("ruleSet", ruleSet);
        map.put("version", version);
        map.put("ruleId", ruleId == null ? "" : ruleId);
        return Map.copyOf(map);
    }

    public static StageDecision fromMap(Map<?, ?> raw) {
        if (raw == null) {
            throw new IllegalArgumentException("decision entry must not be null");
        }
        String ruleSet = stringValue(raw.get("ruleSet"));
        int version = intValue(raw.get("version"));
        String ruleId = stringValue(raw.get("ruleId"));
        return new StageDecision(ruleSet, version, ruleId == null || ruleId.isEmpty() ? null : ruleId);
    }

    private static String stringValue(Object value) {
        return value == null ? null : value.toString();
    }

    private static int intValue(Object value) {
        if (value instanceof Number n) {
            return n.intValue();
        }
        if (value instanceof String s && !s.isBlank()) {
            return Integer.parseInt(s);
        }
        return 0;
    }
}
