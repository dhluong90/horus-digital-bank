package com.horus.bap.customer.application.service;

/**
 * Masks a mobile number for display: keeps the start (normally "+65") and the last digits, hides the digits between, as
 * {@code +65 •••• 4567}. A number too short to keep both ends and still hide something is hidden completely. The full number is
 * never returned by this service's contact read.
 */
public final class PhoneMask {

    static final String HIDDEN = "••••";

    private PhoneMask() {
    }

    public static String mask(String mobile, int visiblePrefix, int visibleSuffix) {
        String number = mobile == null ? "" : mobile.replaceAll("[\\s-]", "");
        if (number.length() <= visiblePrefix + visibleSuffix + 1) {
            return HIDDEN;
        }
        String head = number.substring(0, visiblePrefix);
        String tail = number.substring(number.length() - visibleSuffix);
        return (head.isEmpty() ? "" : head + " ") + HIDDEN + (tail.isEmpty() ? "" : " " + tail);
    }
}
