package com.horus.bap.paymentsbff.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/**
 * One of the customer's Money Locks as payments reports it. {@code balance} and {@code availableBalance} are payments' figures (balance
 * less the active liens); the BFF never computes or adjusts them. {@code unlockAt} is set while the status is UNLOCKING.
 */
public record MoneyLock(String lockId, String accountId, Money amount, String status, Instant lockedAt, Instant unlockRequestedAt,
                        Instant unlockAt, Money balance, Money availableBalance) {
}
