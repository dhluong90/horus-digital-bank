package com.horus.bap.customerbff.domain.model;

/** What the identity provider says about a customer who has just signed in. */
public record SignedInCustomer(String tenantId, String customerId, String displayName) {
}
