package com.horus.bap.payments.application.port.in;

import java.util.List;

/** The payment types of the bank profile and whether each can be used now (#191). */
public interface PaymentTypesUseCase {

    /** One configured payment type. {@code available} is false when the profile switched it off or an operator kill switch is on (#305). {@code proxyMethods} are the PayNow kinds the type takes, sorted; empty for a type that takes none (#695). */
    record PaymentTypeStatus(String paymentType, String serviceLevel, boolean available,
            List<String> proxyMethods) {
    }

    /** Every configured type of the tenant, in code order. */
    List<PaymentTypeStatus> list(String tenantId);
}
