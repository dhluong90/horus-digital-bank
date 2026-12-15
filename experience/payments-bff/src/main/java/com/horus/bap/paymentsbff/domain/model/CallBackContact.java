package com.horus.bap.paymentsbff.domain.model;

/**
 * Who calls and on which number, for the hold screen (screen 25): the bank's display name and the customer's mobile number masked by
 * the customer service. The full number never reaches this service.
 */
public record CallBackContact(String phoneMasked, String bankName) {
}
