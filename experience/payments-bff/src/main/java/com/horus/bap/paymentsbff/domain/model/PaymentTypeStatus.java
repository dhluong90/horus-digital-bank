package com.horus.bap.paymentsbff.domain.model;

import java.util.List;

/**
 * One payment type of the bank profile as payments answers it.
 *
 * @param available    whether it can be used now for the tenant
 * @param proxyMethods the kinds of PayNow proxy it takes; empty when payments names none: the type takes none, or payments is older than
 *                     the field
 */
public record PaymentTypeStatus(boolean available, List<String> proxyMethods) {

    /** A type payments does not list. */
    public static final PaymentTypeStatus UNKNOWN = new PaymentTypeStatus(false, List.of());

    public PaymentTypeStatus {
        proxyMethods = proxyMethods == null ? List.of() : List.copyOf(proxyMethods);
    }
}
