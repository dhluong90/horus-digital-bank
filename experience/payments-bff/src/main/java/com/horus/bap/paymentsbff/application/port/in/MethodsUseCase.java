package com.horus.bap.paymentsbff.application.port.in;

import com.horus.bap.paymentsbff.domain.model.PayMethod;
import java.util.List;

/** The ways to pay the tenant's bank profile allows (#191). */
public interface MethodsUseCase {

    /** The configured ways to pay in display order, each with its availability for the caller's tenant. */
    List<PayMethod> methods(String tenantId, String customerId);
}
