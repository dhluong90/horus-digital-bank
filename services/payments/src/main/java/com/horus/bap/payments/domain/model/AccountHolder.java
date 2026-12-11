package com.horus.bap.payments.domain.model;

import java.util.List;

/**
 * The holder of one core account as the core names them, for the own-bank name check (#370). The name is personal data:
 * {@link #toString()} leaves it out, so a log line or an exception message that prints the record cannot leak it.
 *
 * @param accountId    core account id
 * @param holderName   the name the core holds; null when the core does not say
 * @param status       ACTIVE, DORMANT, RESTRICTED or CLOSED
 * @param restrictions restrictions the core reports, for example CREDIT_BLOCKED
 */
public record AccountHolder(String accountId, String holderName, String status, List<String> restrictions) {

    public AccountHolder {
        restrictions = restrictions == null ? List.of() : List.copyOf(restrictions);
    }

    @Override
    public String toString() {
        return "AccountHolder[accountId=" + accountId + ", status=" + status + "]";
    }
}
