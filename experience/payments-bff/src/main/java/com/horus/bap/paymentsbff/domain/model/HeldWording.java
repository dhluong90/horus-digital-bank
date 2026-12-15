package com.horus.bap.paymentsbff.domain.model;

/**
 * The fixed words for a payment held for a call-back (D-105). They say that the bank will call and when a payment is cancelled if it
 * cannot reach the customer, and nothing about why: never scam, fraud or risk, so a person coaching the customer learns nothing.
 * {@link #TIME_PLACEHOLDER} stands for the date and time the app formats from {@code holdExpiresAt} in the tenant time zone.
 */
public final class HeldWording {

    public static final String TIME_PLACEHOLDER = "{holdExpiresAt}";

    /** Home banner (screen 26). */
    public static final String TITLE = "A payment is on hold";

    /** Activity row (screen 27). */
    public static final String NOTICE = "If we cannot reach you by " + TIME_PLACEHOLDER + ", we will cancel it";

    private HeldWording() {
    }
}
