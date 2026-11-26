package com.horus.bap.customerbff.domain.model;

import com.horus.bap.commons.money.Money;

/** One account as the customer sees it: the name, the last four digits, the booked balance and what can be spent. */
public record AccountView(String accountId, String name, String maskedNumber, Money balance, Money availableBalance) {
}
