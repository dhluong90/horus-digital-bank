package com.horus.bap.paymentsbff.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/**
 * One of the customer's own daily limits as payments reports it. {@code bankMaximum} and {@code used} come with the list; {@code
 * pendingLimit} and {@code pendingEffectiveAt} are set while a raise waits. The BFF never computes or adjusts any of them.
 */
public record CustomerLimit(String limitType, String currency, Money bankMaximum, Money limit, Money used, Money pendingLimit,
                            Instant pendingRequestedAt, Instant pendingEffectiveAt) {
}
