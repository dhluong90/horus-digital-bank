package com.horus.bap.ledger.domain.model;

import com.horus.bap.commons.money.Money;

public record JournalLine(String accountId, Direction direction, Money amount, String glCode) {
    public JournalLine(String accountId, Direction direction, Money amount) {
        this(accountId, direction, amount, null);
    }
}
