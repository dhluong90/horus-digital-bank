package com.horus.bap.paymentsbff.domain.model;

import com.horus.bap.commons.money.Money;

/** The balance and available balance of one of the customer's accounts as payments reports them; the BFF never computes them. */
public record MoneyLockAvailability(String accountId, Money balance, Money availableBalance) {
}
