package com.horus.bap.paymentsbff.application.service;

import com.horus.bap.paymentsbff.application.port.in.MethodsUseCase;
import com.horus.bap.paymentsbff.application.port.out.PaymentsGateway;
import com.horus.bap.paymentsbff.domain.model.PayMethod;
import com.horus.bap.paymentsbff.domain.model.PaymentTypeStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Maps each channel type to the profile payment type behind it and asks payments which types are available for the tenant. */
public class MethodsService implements MethodsUseCase {

    private final PaymentsGateway payments;
    private final Map<String, String> paymentTypeByChannelType;

    /** @param paymentTypeByChannelType channel type to profile payment type; its iteration order is the display order */
    public MethodsService(PaymentsGateway payments, Map<String, String> paymentTypeByChannelType) {
        this.payments = payments;
        this.paymentTypeByChannelType = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(paymentTypeByChannelType));
    }

    @Override
    public List<PayMethod> methods(String tenantId, String customerId) {
        Map<String, PaymentTypeStatus> states = payments.listPaymentTypes(tenantId, customerId);
        List<PayMethod> out = new ArrayList<>();
        paymentTypeByChannelType.forEach((channelType, paymentType) -> {
            PaymentTypeStatus state = states.getOrDefault(paymentType, PaymentTypeStatus.UNKNOWN);
            out.add(new PayMethod(channelType, state.available(), state.proxyMethods()));
        });
        return out;
    }
}
