package com.horus.bap.paymenthubacl.domain.model;

/**
 * A tracking step the hub reported for one order. {@code hubMessageId} is the inbox key, so the same message twice is one
 * event. Tracking never changes the order's status; the ACL relays it as {@code payment-hub.payment.tracked.v1}.
 */
public record TrackingUpdate(String hubMessageId, String endToEndId, String hubReference, TrackingStep step) {
}
