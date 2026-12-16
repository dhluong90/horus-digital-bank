package com.horus.bap.coreacl.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.LocalDate;

/**
 * What the processor returned for one reference. Every figure may be null: a card has a statement balance, a minimum due and a due
 * date; a loan has an instalment and a due date (D-114). The owner is the core's customer id (CIF).
 */
public record CoreBillerFigures(String billerCode, String kind, String customerId, Money statementBalance, Money minimumDue,
                                Money instalment, LocalDate dueDate) {
}
