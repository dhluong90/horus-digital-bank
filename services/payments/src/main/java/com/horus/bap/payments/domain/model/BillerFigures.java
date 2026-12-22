package com.horus.bap.payments.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.LocalDate;

/**
 * What the card or loan processor returned for one reference (D-114). Every figure may be null, and the channel shows a row
 * only for a figure that is present: a card has a statement balance, a minimum due and a due date, a loan has an instalment and a due
 * date. {@code customerId} is the owner as the core knows it; arrears are not requested.
 */
public record BillerFigures(String billerCode, String kind, String customerId, Money statementBalance, Money minimumDue,
                            Money instalment, LocalDate dueDate) {
}
