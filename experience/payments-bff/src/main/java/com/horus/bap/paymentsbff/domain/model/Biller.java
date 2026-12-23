package com.horus.bap.paymentsbff.domain.model;

/**
 * A biller the customer can pay. {@code kind} is {@code UTILITY} for a registered biller, {@code OWN_CARD} or {@code OWN_LOAN} for the
 * bank's own card and loan (an open list: a client treats an unknown value as a plain biller). The settlement account never reaches the channel.
 */
public record Biller(String billerCode, String billerName, String kind, String referenceRegex, String referenceCheck) {
}
