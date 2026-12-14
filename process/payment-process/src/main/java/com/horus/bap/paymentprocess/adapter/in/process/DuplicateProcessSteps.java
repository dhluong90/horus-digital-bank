package com.horus.bap.paymentprocess.adapter.in.process;

import com.horus.bap.paymentprocess.adapter.in.process.OrderV2ProcessSteps.Local;
import com.horus.bap.paymentprocess.adapter.in.process.OrderV2ProcessSteps.Remote;
import com.horus.bap.paymentprocess.application.port.in.DuplicateSteps;
import io.github.dhluong90.bpm.process.spi.AdapterResult;
import io.github.dhluong90.bpm.process.spi.HandlerResult;
import io.github.dhluong90.bpm.process.spi.ServiceAdapter;
import io.github.dhluong90.bpm.process.spi.ServiceTaskHandler;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** The repeat-warning steps of {@code payment-order} (#303). The tenant is always the instance's, from the token that started it. */
public final class DuplicateProcessSteps {

    private DuplicateProcessSteps() {
    }

    /** Remote step: asks payments for an earlier payment like this one; a read, so a retry asks again. */
    public static ServiceAdapter find(DuplicateSteps steps) {
        return new Remote("payments.findDuplicate", call -> {
            String paymentId = text(call.inputs(), "paymentId");
            return AdapterResult.completed(steps.find(TenantGuard.of(call), paymentId));
        });
    }

    /** Local step: opens the question the customer is shown, with the earlier payment found. */
    public static ServiceTaskHandler open(DuplicateSteps steps) {
        return new Local("case.duplicatePrompt", call -> HandlerResult.completed(
                steps.open(TenantGuard.of(call), text(call.inputs(), "paymentId"), new LinkedHashMap<>(call.inputs()))));
    }

    /** Local step: closes the question as CONFIRMED, DECLINED or (anything else) EXPIRED. */
    public static ServiceTaskHandler close(DuplicateSteps steps) {
        return new Local("case.duplicateClose", call -> HandlerResult.completed(
                steps.close(TenantGuard.of(call), text(call.inputs(), "paymentId"), text(call.inputs(), "state"), text(call.inputs(), "actor"))));
    }

    /** Local step on each engine beat of the wait: whether the customer's time to answer has passed. Calls nothing. */
    public static ServiceTaskHandler due(DuplicateSteps steps) {
        return new Local("case.duplicateDue", call -> {
            Map<String, Object> out = new LinkedHashMap<>();
            String since = text(call.inputs(), "waitingSince");
            out.put("due", steps.windowPassed(TenantGuard.of(call), since == null ? null : Instant.parse(since)));
            return HandlerResult.completed(out);
        });
    }

    private static String text(Map<String, Object> in, String name) {
        Object v = in.get(name);
        return v == null || v.toString().isEmpty() ? null : v.toString();
    }
}
