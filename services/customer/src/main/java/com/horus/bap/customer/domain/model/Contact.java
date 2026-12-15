package com.horus.bap.customer.domain.model;

/** How the bank reaches a customer, as a channel may see it: the mobile number already masked, and the bank's display name. */
public record Contact(String partyId, String mobileMasked, String bankName) {
}
