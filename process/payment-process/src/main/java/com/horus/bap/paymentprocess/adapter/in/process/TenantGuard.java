package com.horus.bap.paymentprocess.adapter.in.process;

import io.github.dhluong90.bpm.process.spi.AdapterCall;
import io.github.dhluong90.bpm.process.spi.ServiceCall;
import java.util.Map;

/**
 * The one place a process step gets its tenant (#376). The tenant is the token's. A {@code tenantId} process variable
 * never selects it: one that disagrees, or a token with no tenant, fails the step closed. Only this class may read that
 * variable.
 */
final class TenantGuard {

    static final String ERROR_CODE = "TENANT_MISMATCH";
    private static final String VARIABLE = "tenantId";

    private TenantGuard() {
    }

    /** Thrown when the tenant cannot be trusted; its message carries no tenant value and no payment data. */
    static final class TenantMismatchException extends RuntimeException {
        TenantMismatchException(String reason) {
            super(reason, null, false, false);
        }
    }

    static String of(AdapterCall call) {
        return resolve(call.tenantId(), call.inputs());
    }

    static String of(ServiceCall call) {
        return resolve(call.tenantId(), call.inputs());
    }

    private static String resolve(String tokenTenant, Map<String, Object> inputs) {
        if (tokenTenant == null || tokenTenant.isBlank()) {
            throw new TenantMismatchException("the token carries no tenant");
        }
        Object variable = inputs == null ? null : inputs.get(VARIABLE);
        if (variable != null && !variable.toString().isBlank() && !variable.toString().equals(tokenTenant)) {
            throw new TenantMismatchException("a tenantId variable disagrees with the token tenant");
        }
        return tokenTenant;
    }
}
