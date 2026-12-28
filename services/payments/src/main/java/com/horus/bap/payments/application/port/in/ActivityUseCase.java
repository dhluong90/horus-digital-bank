package com.horus.bap.payments.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.out.OrderReferences.Brief;
import com.horus.bap.payments.application.port.out.OrderReferences.NotSent;
import com.horus.bap.payments.domain.model.Recall;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** Activity and receipts, read from the core and joined to our orders (#322, D-090, D-116, D-118). */
public interface ActivityUseCase {

    record Item(String entryId, String direction, Money amount, String entryType, LocalDate bookingDate, Instant postedAt, String reference,
                String counterpartyNameMasked, String description, Brief payment) {
    }

    /** @param notSent payments that were not sent and that stand between the entries of this page, newest first */
    record Page(List<Item> data, List<Brief> inProgress, List<NotSent> notSent, String nextCursor, boolean hasNext, LocalDate earliestAvailableDate) {
    }

    /** One entry with the payer's note, for its owner's detail screen only (D-115). */
    record Detail(Item item, String payerNote) {
    }

    record Receipt(Brief payment, String coreEntryId, LocalDate bookingDate, Recall recall, RecallUseCase.Assessment recallOptions) {
    }

    /** One account, newest first. The account must be the customer's, else {@code ACCOUNT_NOT_FOUND}. */
    Page activity(String tenantId, String partyId, String accountId, String cursor, Integer limit);

    Optional<Detail> entry(String tenantId, String partyId, String accountId, String reference);

    /** The receipt of one order of the customer, or 404. */
    Receipt receipt(String tenantId, String partyId, String paymentId, String deviceId);
}
