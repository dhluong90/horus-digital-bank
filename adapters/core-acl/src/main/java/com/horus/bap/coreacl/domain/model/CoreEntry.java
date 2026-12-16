package com.horus.bap.coreacl.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import java.time.LocalDate;

/**
 * One booked entry of a core account. {@code counterpartyNameMasked}, {@code payerNote} and {@code description} are already
 * cleaned and masked by {@link EntryText}; the raw text never leaves the backend (fail closed).
 */
public record CoreEntry(String entryId, String accountId, String direction, Money amount, String entryType, LocalDate bookingDate,
                        LocalDate valueDate, Instant postedAt, String reference, String endToEndId, String holdId,
                        String counterpartyNameMasked, String payerNote, String description, Money balanceAfter) {

    public static final java.util.Set<String> TYPES =
            java.util.Set.of("PAYMENT", "HOLD_CAPTURE", "RETURN", "CREDIT", "FEE", "REVERSAL", "OTHER");
}
