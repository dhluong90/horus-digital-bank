package com.horus.bap.paymentsbff.domain.model;

import java.time.Instant;

/** A PayNow proxy the customer linked to one of their accounts. Only the masked number or NRIC is ever held or shown. */
public record ProxyRegistration(String registrationId, String proxyType, String maskedProxy, String accountId, String maskedName,
                                Instant registeredAt) {
}
