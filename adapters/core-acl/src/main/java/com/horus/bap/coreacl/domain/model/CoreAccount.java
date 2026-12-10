package com.horus.bap.coreacl.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.LocalDate;
import java.util.List;

/**
 * A core account as the digital bank reads it. Available balance is balance less active holds and liens. {@code customerId}
 * is the core's owner (CIF) and {@code productCode} the core product; either may be null when the core does not say.
 */
public record CoreAccount(String accountId, String customerId, String productCode, String currency, String status,
                          List<String> restrictions, Money balance, Money availableBalance, LocalDate businessDate) {
}
