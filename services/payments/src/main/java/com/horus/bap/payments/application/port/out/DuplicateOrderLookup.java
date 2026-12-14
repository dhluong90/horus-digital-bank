package com.horus.bap.payments.application.port.out;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import java.util.Collection;
import java.util.Optional;

/** Reads the orders a new order may repeat. Every predicate carries the tenant. */
public interface DuplicateOrderLookup {

    /** The earlier order as stored; {@code payeeName} is the stored creditor name, not yet masked. */
    record Row(String paymentId, String paymentType, Money amount, String payeeName, Instant createdAt) {
    }

    /**
     * The newest order, other than {@code paymentId}, of the same tenant, party, debtor account, payment type, amount and payee
     * (account and bank, or the proxy value its lookup resolved), created at or after {@code since} and not after the order itself,
     * whose state is one of {@code countedStates}.
     */
    Optional<Row> newestRepeat(String tenantId, String paymentId, Instant since, Collection<String> countedStates);
}
