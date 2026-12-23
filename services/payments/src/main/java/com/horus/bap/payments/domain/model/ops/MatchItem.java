package com.horus.bap.payments.domain.model.ops;

import com.horus.bap.payments.domain.model.v2.HubStatus;
import java.time.Instant;

/**
 * One line of a match run. {@code ourStatus} and {@code hubStatus} are absent on the side that has no record. {@code classification} is
 * set for OURS_ONLY: IN_FLIGHT and ROLLS_TO_NEXT_DAY are expected and need no work, EXCEPTION is not; on a line both hold it names an amount
 * or currency difference, or a late item after a provisional close. {@code currency} and {@code amountMinor} are ours (the hub's for a
 * hub-only line); {@code hubCurrency} and {@code hubAmountMinor} are the hub's. Nothing here changes an order.
 */
public record MatchItem(String itemId, MatchOutcome outcome, String paymentId, String endToEndId, String hubReference, String ourStatus,
                        StatusClass ourClass, HubStatus hubStatus, StatusClass hubClass, String currency, long amountMinor,
                        String hubCurrency, Long hubAmountMinor, Instant hubStatusAt, String classification, String detail, String repairCaseId, String moneyCaseId) {

    public static final String EXCEPTION = "EXCEPTION";

    /** Needs a person: a mismatch, a hub-only order or an ours-only order that is an exception. */
    public boolean needsWork() {
        return outcome == MatchOutcome.MISMATCH || outcome == MatchOutcome.HUB_ONLY
                || (outcome == MatchOutcome.OURS_ONLY && EXCEPTION.equals(classification));
    }

    public MatchItem withLinks(String repair, String money) {
        return new MatchItem(itemId, outcome, paymentId, endToEndId, hubReference, ourStatus, ourClass, hubStatus, hubClass, currency,
                amountMinor, hubCurrency, hubAmountMinor, hubStatusAt, classification, detail, repair, money);
    }
}
