package com.horus.bap.coreacl.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.LocalDate;
import java.util.List;

/**
 * A core account as the digital bank reads it. Available balance is balance less active holds and liens. {@code customerId}
 * is the core's owner (CIF), {@code productCode} the core product and {@code holderName} the name the core holds for the
 * account holder (personal data, never logged); each may be null when the core does not say. {@code liens} are the
 * liens that lock funds now, listed apart from holds.
 */
public record CoreAccount(String accountId, String customerId, String productCode, String currency, String status,
                          List<String> restrictions, Money balance, Money availableBalance, LocalDate businessDate, String holderName,
                          List<Lien> liens) {
}
