package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.paymentprocess.application.port.in.StepUpSteps;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Done;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Outcome;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Refused;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** Step-up wait of the payment order: request, sign with the customer's token, expire (#409). */
public class StepUpStepsService implements StepUpSteps {

    public static final String STEP_UP_EXPIRED = "STEP_UP_EXPIRED";

    /** The step-up window of a tenant. */
    @FunctionalInterface
    public interface Windows {
        Duration forTenant(String tenantId);
    }

    private final OrdersV2Gateway orders;
    private final Windows windows;
    private final Clock clock;

    public StepUpStepsService(OrdersV2Gateway orders, Windows windows, Clock clock) {
        this.orders = orders;
        this.windows = windows;
        this.clock = clock;
    }

    @Override
    public Map<String, Object> requestAuthorisation(String tenantId, String key, String paymentId) {
        Map<String, Object> out = result(orders.requestAuthorisation(tenantId, key, paymentId), "REQUESTED");
        out.put("waitingSince", clock.instant().toString());
        return out;
    }

    @Override
    public Map<String, Object> sign(String tenantId, String key, String paymentId, String stepUpToken) {
        return result(orders.sign(tenantId, key, paymentId, stepUpToken), "SIGNED");
    }

    @Override
    public Map<String, Object> expire(String tenantId, String key, String paymentId) {
        Map<String, Object> out = result(orders.expire(tenantId, key, paymentId), "EXPIRED");
        if ("EXPIRED".equals(out.get("outcome"))) {
            out.put("reasonCode", STEP_UP_EXPIRED);
            out.put("reasonMessage", "The payment was not confirmed in time and has expired.");
        }
        return out;
    }

    @Override
    public boolean windowPassed(String tenantId, Instant waitingSince) {
        return waitingSince != null && !clock.instant().isBefore(waitingSince.plus(windows.forTenant(tenantId)));
    }

    private static Map<String, Object> result(Outcome outcome, String done) {
        Map<String, Object> m = new LinkedHashMap<>();
        switch (outcome) {
            case Done d -> {
                m.put("outcome", done);
                m.put("reasonCode", "");
                m.put("reasonMessage", "");
            }
            case Refused r -> {
                m.put("outcome", "REFUSED");
                m.put("reasonCode", r.refusal().code());
                m.put("reasonMessage", r.refusal().message() == null ? r.refusal().code() : r.refusal().message());
            }
        }
        return m;
    }
}
