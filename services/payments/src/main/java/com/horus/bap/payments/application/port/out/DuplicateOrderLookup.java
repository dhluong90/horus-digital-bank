package com.horus.bap.payments.application.port.out;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import java.util.Collection;
import java.util.Optional;

/** Reads the orders a new order may repeat. Every predicate carries the tenant. */
public interface DuplicateOrderLookup {

    /** The earlier order. It carries no payee: {@code MaskedPayees} names it. */
    record Row(String paymentId, String paymentType, Money amount, Instant createdAt) {
    }

    /**
     * The newest order, other than {@code paymentId}, of the same tenant, party, debtor account, payment type, amount and payee
     * (account and bank, or the proxy value its lookup resolved), created at or after {@code since} and not after the order itself,
     * whose state is one of {@code countedStates}.
     */
    Optional<Row> newestRepeat(String tenantId, String paymentId, Instant since, Collection<String> countedStates);
}
