package com.horus.bap.paymentprocess.adapter.in.process;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.domain.model.StepKey;
import io.github.dhluong90.bpm.process.spi.AdapterCall;
import io.github.dhluong90.bpm.process.spi.ServiceCall;
import java.math.BigDecimal;
import java.util.Map;

/** Shared input extraction and tenant resolution helpers for process step adapters and handlers. */
final class ProcessStepSupport {

    private ProcessStepSupport() {
    }

    static String tenantId(AdapterCall call) {
        String explicit = str(call.inputs(), "tenantId");
        return isBlank(explicit) ? call.tenantId() : explicit;
    }

    static String tenantId(ServiceCall call) {
        String explicit = str(call.inputs(), "tenantId");
        return isBlank(explicit) ? call.tenantId() : explicit;
    }

    static String stepKey(AdapterCall call, String subprocess, String step) {
        String paymentId = str(call.inputs(), "paymentId");
        String businessKey = call.businessKey();
        String fallbackId = (businessKey != null && !businessKey.isBlank() && !businessKey.contains(":"))
                ? businessKey
                : "pmt_unknown";
        String effectivePaymentId = isBlank(paymentId) ? fallbackId : paymentId;
        int occurrence = integer(call.inputs(), "occurrence", 1);
        return StepKey.of(effectivePaymentId, subprocess, step, occurrence).value();
    }

    static String str(Map<String, Object> inputs, String name) {
        if (inputs == null) {
            return null;
        }
        Object v = inputs.get(name);
        return v == null ? null : v.toString();
    }

    static boolean bool(Map<String, Object> inputs, String name, boolean fallback) {
        if (inputs == null) {
            return fallback;
        }
        Object v = inputs.get(name);
        if (v instanceof Boolean b) {
            return b;
        }
        if (v instanceof String s && !s.isBlank()) {
            return Boolean.parseBoolean(s.trim());
        }
        return fallback;
    }

    static int integer(Map<String, Object> inputs, String name, int fallback) {
        if (inputs == null) {
            return fallback;
        }
        Object v = inputs.get(name);
        if (v instanceof Number n) {
            return n.intValue();
        }
        if (v instanceof String s && !s.isBlank()) {
            return Integer.parseInt(s.trim());
        }
        return fallback;
    }

    static Money money(Map<String, Object> inputs, String currencyField, String minorField) {
        String currency = str(inputs, currencyField);
        Object raw = inputs == null ? null : inputs.get(minorField);
        long minor;
        if (raw instanceof Number n) {
            minor = n instanceof BigDecimal b ? b.longValueExact() : n.longValue();
        } else if (raw instanceof String s && !s.isBlank()) {
            minor = Long.parseLong(s.trim());
        } else {
            throw new IllegalArgumentException(minorField + " is not a number");
        }
        return Money.ofMinor(currency, minor);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
