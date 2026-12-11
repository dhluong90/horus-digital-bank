package com.horus.bap.customer.application.service;

import com.horus.bap.customer.application.port.in.PayeeUseCase.Add;
import com.horus.bap.customer.domain.model.Payee;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The facts the customer approves with a step-up, rebuilt here from the request and the stored payee, never taken from what the
 * app sent as its binding (ADR-0010). The same keys are used by the payments-bff when it starts the challenge.
 */
public final class PayeeBindings {

    public static final String ADD = "PAYEE_ADD";
    public static final String RENAME = "PAYEE_RENAME";
    public static final String DELETE = "PAYEE_DELETE";

    private PayeeBindings() {
    }

    /** payeeType ({@code ACCOUNT} or {@code PROXY}) and payeeRef ({@code bankCode:account} or {@code PROXYTYPE:value}). */
    public static Map<String, String> forAdd(Add c) {
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("payeeType", c.proxyType() != null && !c.proxyType().isBlank() ? "PROXY" : "ACCOUNT");
        facts.put("payeeRef", Payee.targetKey(c.accountId(), c.bankCode(), c.proxyType(), c.proxyValue()));
        return facts;
    }

    public static Map<String, String> forRename(String payeeId, String newName) {
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("payeeId", payeeId);
        facts.put("name", PayeeService.cleanName(newName));
        return facts;
    }

    public static Map<String, String> forDelete(String payeeId) {
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("payeeId", payeeId);
        return facts;
    }
}
