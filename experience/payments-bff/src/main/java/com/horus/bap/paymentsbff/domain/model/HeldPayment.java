package com.horus.bap.paymentsbff.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/**
 * One of the customer's own payments held for the bank to call (#304, D-105): what Home and Activity show. The two times are the
 * server's; nothing here says why the payment is held.
 *
 * @param channelType the configured channel type of a PayNow type added by configuration, else null
 * @param toAccountId the receiving account when it is at this bank, else null (the payee is not named here)
 */
public record HeldPayment(String paymentId, String type, String toAccountId, Money amount, Instant createdAt, PaymentStatus.Hold hold,
                          String channelType) {

    /** A held payment of a built-in type: no configured channel type. */
    public HeldPayment(String paymentId, String type, String toAccountId, Money amount, Instant createdAt, PaymentStatus.Hold hold) {
        this(paymentId, type, toAccountId, amount, createdAt, hold, null);
    }
}
