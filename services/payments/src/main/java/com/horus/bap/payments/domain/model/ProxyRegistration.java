package com.horus.bap.payments.domain.model;

import java.time.Instant;

/**
 * A PayNow proxy a customer has linked to one of their accounts. {@code maskedProxy} is all this service keeps of the mobile
 * number or NRIC; the hub holds the directory entry.
 */
public record ProxyRegistration(String tenantId, String registrationId, String partyId, String proxyType, String maskedProxy,
                                String accountId, String maskedName, String hubRegistrationId, String authorisationRef,
                                Status status, Instant registeredAt, Instant removedAt) {

    public enum Status { ACTIVE, REMOVED }

    /** "+6591234567" becomes "****4567"; "S1234567D" becomes "S****67D". */
    public static String mask(String proxyType, String value) {
        if ("NRIC".equals(proxyType)) {
            return value.charAt(0) + "****" + value.substring(value.length() - 3);
        }
        return "****" + value.substring(value.length() - 4);
    }
}
