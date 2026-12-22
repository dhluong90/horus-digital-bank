package com.horus.bap.paymentsbff.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.LocalDate;

/** What the card or loan processor returned for one reference (D-114). Each figure is null when the processor gave none, and the app shows no row for it. */
public record BillerFigures(Money statementBalance, Money minimumDue, Money instalment, LocalDate dueDate) {
}
