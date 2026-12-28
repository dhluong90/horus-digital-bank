package com.horus.bap.paymentsbff.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/**
 * One of the customer's own payments that waits for them to confirm it, or that was not confirmed in time (#716, D-155). Nothing here says what
 * came before.
 *
 * @param channelType     the configured channel type of a PayNow type added by configuration, else null
 * @param toAccountId     the receiving account when it is at this bank, else null
 * @param payeeNameMasked the payee's name, masked, or null
 * @param payeeId         the saved payee the payment was made to, or null
 * @param state           WAITING, NOT_CONFIRMED, or a later value the app leaves out
 */
public record PaymentToConfirm(String paymentId, String type, String channelType, String fromAccountId, String toAccountId,
                               String payeeNameMasked, String payeeId, Money amount, Instant createdAt, Instant confirmBy, String state) {
}
