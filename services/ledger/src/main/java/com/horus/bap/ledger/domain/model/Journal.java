package com.horus.bap.ledger.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import java.util.List;

/**
 * One double-entry journal. Debits equal credits in every currency; {@link #transfer} builds a balanced pair, and the
 * constructor refuses anything else. PENDING until the core has accepted the posting, then POSTED and SYNCED.
 */
public record Journal(String tenantId, String journalId, String paymentId, String holdId, Status status, String coreReference,
                      List<JournalLine> lines, Instant postedAt) {

    public enum Status { PENDING, POSTED }

    public Journal {
        lines = List.copyOf(lines);
        if (lines.size() < 2) {
            throw new IllegalArgumentException("a journal needs at least two lines");
        }
        Money debit = total(lines, Direction.DEBIT);
        Money credit = total(lines, Direction.CREDIT);
        if (debit.compareTo(credit) != 0) {
            throw new IllegalArgumentException("journal is not balanced: debit " + debit + " credit " + credit);
        }
    }

    public static Journal transfer(String tenantId, String journalId, String paymentId, String holdId, String debitAccountId,
                                   String creditAccountId, Money amount) {
        if (debitAccountId.equals(creditAccountId)) {
            throw new IllegalArgumentException("debit and credit account are the same");
        }
        return new Journal(tenantId, journalId, paymentId, holdId, Status.PENDING, null, List.of(
                new JournalLine(debitAccountId, Direction.DEBIT, amount),
                new JournalLine(creditAccountId, Direction.CREDIT, amount)), null);
    }

    public Journal posted(String coreReference, Instant at) {
        return new Journal(tenantId, journalId, paymentId, holdId, Status.POSTED, coreReference, lines, at);
    }

    public boolean isPosted() {
        return status == Status.POSTED;
    }

    public Money amount() {
        return total(lines, Direction.DEBIT);
    }

    private static Money total(List<JournalLine> lines, Direction direction) {
        return lines.stream().filter(l -> l.direction() == direction).map(JournalLine::amount)
                .reduce(Money.zero(lines.get(0).amount().currency().getCurrencyCode()), Money::plus);
    }
}
