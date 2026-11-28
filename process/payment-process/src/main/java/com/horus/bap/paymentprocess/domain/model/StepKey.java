package com.horus.bap.paymentprocess.domain.model;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Deterministic idempotency key for remote process steps and scheme messages (ADR-0007 D2.4).
 * Format: {@code {paymentId}:{subprocess}:{step}:{occurrence}}.
 */
public record StepKey(String paymentId, String subprocess, String step, int occurrence) {

    public StepKey {
        if (isBlank(paymentId) || paymentId.contains(":")) {
            throw new IllegalArgumentException("paymentId must be non-blank without ':'");
        }
        if (isBlank(subprocess) || subprocess.contains(":")) {
            throw new IllegalArgumentException("subprocess must be non-blank without ':'");
        }
        if (isBlank(step) || step.contains(":")) {
            throw new IllegalArgumentException("step must be non-blank without ':'");
        }
        if (occurrence < 1) {
            throw new IllegalArgumentException("occurrence must be >= 1");
        }
    }

    public static StepKey of(String paymentId, String subprocess, String step, int occurrence) {
        return new StepKey(paymentId, subprocess, step, occurrence);
    }

    public static StepKey fromInputs(Map<String, Object> inputs, String fallbackId, String defaultSubprocess, String defaultStep) {
        String id = firstNonBlank(stringValue(inputs, "paymentId"), fallbackId);
        String subprocess = firstNonBlank(stringValue(inputs, "subprocess"), defaultSubprocess);
        String step = firstNonBlank(stringValue(inputs, "step"), defaultStep);
        int occurrence = intValue(inputs, "occurrence", 1);
        return new StepKey(id, subprocess, step, occurrence);
    }

    public String value() {
        return paymentId + ":" + subprocess + ":" + step + ":" + occurrence;
    }

    public StepKey nextOccurrence() {
        return new StepKey(paymentId, subprocess, step, occurrence + 1);
    }

    public static String railInstructionId(String uetr, int railAttempt) {
        if (isBlank(uetr)) {
            throw new IllegalArgumentException("uetr must be non-blank");
        }
        if (railAttempt < 1) {
            throw new IllegalArgumentException("railAttempt must be >= 1");
        }
        return uetr + "-" + railAttempt;
    }

    private static String firstNonBlank(String primary, String fallback) {
        return isBlank(primary) ? fallback : primary;
    }

    private static String stringValue(Map<String, Object> inputs, String key) {
        if (inputs == null) {
            return null;
        }
        Object val = inputs.get(key);
        return val == null ? null : val.toString();
    }

    private static int intValue(Map<String, Object> inputs, String key, int defaultValue) {
        if (inputs == null) {
            return defaultValue;
        }
        Object val = inputs.get(key);
        if (val == null || val.toString().isBlank()) {
            return defaultValue;
        }
        if (val instanceof BigDecimal bd) {
            return bd.intValueExact();
        }
        if (val instanceof Number n) {
            return n.intValue();
        }
        return Integer.parseInt(val.toString().trim());
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
