package com.horus.bap.payments.application.port.in;

import com.horus.bap.commons.money.Money;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/** Finds the customer's own earlier payment that a new order repeats (#303, DBK-F-045). */
public interface DuplicateCheckUseCase {

    /**
     * What the customer is shown of the earlier payment: the payee name masked as D-099 says (never the full name), the amount and
     * when it was made. No account number, no proxy value, no reference.
     */
    record Earlier(String paymentId, String paymentType, Money amount, String payeeNameMasked, Instant createdAt) {
    }

    /**
     * The newest earlier order of the same tenant, customer (party) and debtor account, to the same payee, of the same type and
     * amount, made inside {@code window} before now and already authorised or sent. Another customer's, another account's or
     * another tenant's order never matches, and an order that was rejected, expired or never authorised does not count.
     *
     * @throws com.horus.bap.payments.application.service.OrderNotFound the order does not exist for the tenant
     */
    Optional<Earlier> find(String tenantId, String paymentId, Duration window);
}
