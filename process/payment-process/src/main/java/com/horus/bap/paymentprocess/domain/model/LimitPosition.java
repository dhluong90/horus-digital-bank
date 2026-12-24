package com.horus.bap.paymentprocess.domain.model;

import com.horus.bap.commons.money.Money;

/** What {@code payments} holds for one customer, limit type and channel: the day's reserved total and the limits set there; null means none. */
public record LimitPosition(Money reserved, Money bankDaily, Money bankPerPayment, Money customerDaily) {
}
