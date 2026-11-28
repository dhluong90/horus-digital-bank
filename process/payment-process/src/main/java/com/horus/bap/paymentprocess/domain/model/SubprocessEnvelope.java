package com.horus.bap.paymentprocess.domain.model;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Shared call envelope passed into every reusable payment subprocess (ADR-0007 D2.1 and D2.9).
 */
public record SubprocessEnvelope(String paymentId, String uetr, String paymentType, String channel, int tenantProfileVersion,
                                 int occurrence, boolean stageEnabled) {

    public SubprocessEnvelope {
        if (isBlank(paymentId)) {
            throw new IllegalArgumentException("paymentId is required");
        }
        if (isBlank(uetr)) {
            throw new IllegalArgumentException("uetr is required");
        }
        if (isBlank(paymentType)) {
            throw new IllegalArgumentException("paymentType is required");
        }
        if (isBlank(channel)) {
            throw new IllegalArgumentException("channel is required");
        }
        if (tenantProfileVersion < 1) {
            throw new IllegalArgumentException("tenantProfileVersion must be >= 1");
        }
        if (occurrence < 1) {
            throw new IllegalArgumentException("occurrence must be >= 1");
        }
    }

    public SubprocessEnvelope(String paymentId, String uetr, String paymentType, String channel, int tenantProfileVersion,
                              int occurrence) {
        this(paymentId, uetr, paymentType, channel, tenantProfileVersion, occurrence, true);
    }

    public Map<String, Object> toVariables() {
        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("paymentId", paymentId);
        vars.put("uetr", uetr);
        vars.put("paymentType", paymentType);
        vars.put("channel", channel);
        vars.put("tenantProfileVersion", tenantProfileVersion);
        vars.put("occurrence", occurrence);
        vars.put("stageEnabled", stageEnabled);
        return Map.copyOf(vars);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
