package com.horus.bap.paymentsbff.domain.model;

/** A bank on the FAST list, with the account format the app may check while the customer types. */
public record FastParticipant(String bankCode, String bankName, String bic, String accountFormatRegex, int minLength, int maxLength, boolean active) {
}
